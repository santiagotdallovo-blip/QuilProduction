package com.santiovox.quilproduction.accounts

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.santiovox.quilproduction.agent.Endpoint
import com.santiovox.quilproduction.runtime.NetClass
import com.santiovox.quilproduction.runtime.NetGuard
import com.santiovox.quilproduction.runtime.SecretPolicy
import com.santiovox.quilproduction.runtime.SecretVault
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.santiovox.quilproduction.runtime.lost
import okhttp3.Dns
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * V5 §32: gateway OAuth 2.0 / OpenID Connect do Quil. Authorization Code + PKCE S256 pelo NAVEGADOR do sistema (Custom
 * Tabs; nunca WebView embutido), state e nonce de uso único, id_token conferido (assinatura pelo JWKS, emissor,
 * audiência/azp, validade, nonce).
 *
 * Modelo de isolamento (revisto depois da auditoria da 4.7.0):
 *  - **Cada conexão pertence a UM app.** O login, os tokens e os escopos são daquele app; o handle de um app não vale em
 *    outro. Assim o escopo concedido a um app é o escopo do token que ele usa (antes, um token compartilhado podia
 *    carregar escopos de outro app).
 *  - **Provedores imutáveis e com dono.** Um provedor proposto por app fica no espaço daquele app e nunca substitui outro;
 *    a conexão guarda a impressão (SHA-256) da definição e recusa uso se ela mudar.
 *  - **Tokens no cofre por destino**, com a lista de hosts fixada na conexão: renovar nunca amplia hosts.
 *  - **Rede endurecida:** sem seguir redirecionamentos, DNS conferido (rede local só para provedor local declarado;
 *    loopback nunca), respostas com tamanho máximo.
 */
object OAuthGateway {
    /** Provedor (sem segredos; o client_secret, se houver, fica no cofre). [owner] = app que propôs (null = do Quil). */
    data class Provider(
        val id: String,
        val name: String,
        val issuer: String?,
        val authorizationEndpoint: String,
        val tokenEndpoint: String,
        val revocationEndpoint: String?,
        val userinfoEndpoint: String?,
        val jwksUri: String?,
        val clientId: String,
        val scopes: List<String>,
        val apiHosts: List<String>,
        val allowHttpLocal: Boolean = false,
        val owner: String? = null,
    ) {
        val oidc get() = issuer != null && jwksUri != null
        val key get() = if (owner == null) id else "$owner/$id"

        fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("issuer", issuer ?: JSONObject.NULL)
            .put("authorizationEndpoint", authorizationEndpoint).put("tokenEndpoint", tokenEndpoint)
            .put("revocationEndpoint", revocationEndpoint ?: JSONObject.NULL).put("userinfoEndpoint", userinfoEndpoint ?: JSONObject.NULL)
            .put("jwksUri", jwksUri ?: JSONObject.NULL).put("clientId", clientId).put("scopes", JSONArray(scopes))
            .put("apiHosts", JSONArray(apiHosts)).put("allowHttpLocal", allowHttpLocal).put("owner", owner ?: JSONObject.NULL)

        /** Impressão da definição: a conexão recusa uso se o provedor mudar depois do login. */
        fun fingerprint(): String = MessageDigest.getInstance("SHA-256").digest(toJson().toString().toByteArray()).joinToString("") { "%02x".format(it) }

        companion object {
            private fun opt(o: JSONObject, k: String) = o.optString(k).takeIf { it.isNotEmpty() && !o.isNull(k) }
            fun fromJson(o: JSONObject) = Provider(
                o.getString("id"), o.getString("name"), opt(o, "issuer"), o.getString("authorizationEndpoint"), o.getString("tokenEndpoint"),
                opt(o, "revocationEndpoint"), opt(o, "userinfoEndpoint"), opt(o, "jwksUri"), o.getString("clientId"),
                list(o.optJSONArray("scopes")), list(o.optJSONArray("apiHosts")), o.optBoolean("allowHttpLocal"), opt(o, "owner"),
            )
        }
    }

    /** Uma conta conectada por um app (handle opaco = [id]). */
    data class Connection(
        val id: String, val appId: String, val providerKey: String, val providerHash: String, val subject: String,
        val email: String?, val name: String?, val scopes: List<String>, val hosts: List<String>, val tokenHosts: List<String>,
        val createdAt: Long, val kind: String = "oauth",
    ) {
        fun toJson(): JSONObject = JSONObject().put("id", id).put("app", appId).put("provider", providerKey).put("providerHash", providerHash)
            .put("subject", subject).put("email", email ?: JSONObject.NULL).put("name", name ?: JSONObject.NULL).put("scopes", JSONArray(scopes))
            .put("hosts", JSONArray(hosts)).put("tokenHosts", JSONArray(tokenHosts)).put("createdAt", createdAt).put("kind", kind)

        companion object {
            private fun opt(o: JSONObject, k: String) = o.optString(k).takeIf { it.isNotEmpty() && !o.isNull(k) }
            fun fromJson(o: JSONObject) = Connection(o.getString("id"), o.getString("app"), o.getString("provider"), o.optString("providerHash"),
                o.getString("subject"), opt(o, "email"), opt(o, "name"), list(o.optJSONArray("scopes")), list(o.optJSONArray("hosts")),
                list(o.optJSONArray("tokenHosts")), o.optLong("createdAt"), o.optString("kind", "oauth"))
        }
    }

    private fun list(a: JSONArray?) = a?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }.orEmpty()

    private class Pending(val appId: String, val provider: Provider, val verifier: String, val nonce: String, val redirect: String,
                          val scopes: List<String>, val created: Long, val result: CompletableDeferred<Connection>)

    private val pending = ConcurrentHashMap<String, Pending>()
    private const val PENDING_TTL_MS = 10 * 60_000L
    private const val MAX_JSON_BYTES = 1 shl 20
    private const val MAX_RESPONSE = 64 * 1024 * 1024
    private val lock = Any()
    @Volatile private var vault: SecretVault? = null

    /** Quem abre a página de autorização. Os testes trocam por um "navegador" que segue o redirecionamento sozinho. */
    @Volatile var browser: (Context, Uri) -> Unit = { c, uri -> openBrowser(c, uri) }

    /** Últimas rejeições (diagnóstico e testes): o motivo, nunca código ou tokens. */
    private val rejectionLog = ArrayDeque<String>()
    val rejections: List<String> get() = synchronized(rejectionLog) { rejectionLog.toList() }
    fun clearRejections() = synchronized(rejectionLog) { rejectionLog.clear() }

    fun redirectUri(c: Context) = "${c.packageName}:/oauth2redirect"

    fun isPending(state: String?) = state != null && pending.containsKey(state)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("contas", Context.MODE_PRIVATE)

    private fun vault(c: Context): SecretVault = vault ?: synchronized(this) {
        vault ?: SecretVault(File(c.applicationContext.filesDir, "contas/segredos.json").apply { parentFile?.mkdirs() }, "quil.accounts.secrets")
            .also { vault = it }
    }

    // ------------------------------------------------------------------ rede endurecida

    /** DNS que recusa loopback/reservados sempre e rede local quando o provedor não é local. */
    private class GuardDns(private val allowLan: Boolean) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = Dns.SYSTEM.lookup(hostname)
            val ok = all.filter { a -> when (NetGuard.classify(a)) { NetClass.PUBLIC -> true; NetClass.LAN -> allowLan; NetClass.NEVER -> false } }
            if (ok.isEmpty()) throw java.net.UnknownHostException("destino fora da internet pública recusado: $hostname")
            return ok
        }
    }

    private val base = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val publicHttp = base.newBuilder().dns(GuardDns(allowLan = false)).build()
    private val localHttp = base.newBuilder().dns(GuardDns(allowLan = true)).build()
    private fun http(p: Provider) = if (p.allowHttpLocal) localHttp else publicHttp

    // ------------------------------------------------------------------ validação de provedores

    private val LABEL = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")

    private fun hostOf(url: String?): String? = url?.toHttpUrlOrNull()?.host

    /** Nome DNS público válido (ou, num provedor local, IP privado/nome local). ".x.y" = domínio e subdomínios. */
    fun validApiHost(entry: String, allowLocal: Boolean): Boolean {
        val wildcard = entry.startsWith(".")
        val h = entry.removePrefix(".").lowercase()
        if (h.isEmpty() || h.length > 253) return false
        NetGuard.literalAddress(h)?.let { ip -> return !wildcard && allowLocal && NetGuard.classify(ip) == NetClass.LAN } // loopback nunca
        if (!h.contains('.')) return !wildcard && allowLocal && h != "localhost" && Endpoint.localName(h)
        val labels = h.split('.')
        if (!labels.all { LABEL.matches(it) }) return false
        if (labels.last().all { it.isDigit() }) return false
        // ".com", ".com.br" etc.: amplo demais (aproximação sem a lista de sufixos públicos: exige 2 rótulos e o 1º com 4+)
        if (wildcard && (labels.size < 2 || (labels.size == 2 && labels[0].length <= 3))) return false
        return true
    }

    /** Regras de um provedor proposto. O endpoint de token tem de estar no host da autorização ou do emissor. */
    fun validate(p: Provider) {
        if (!Regex("[a-z0-9][a-z0-9._-]{0,40}").matches(p.id)) throw OAuthException("bad_provider", "id do provedor: letras minúsculas, números, . _ -")
        listOfNotNull(p.authorizationEndpoint, p.tokenEndpoint, p.revocationEndpoint, p.userinfoEndpoint, p.jwksUri, p.issuer).forEach {
            Endpoint.check(it, p.allowHttpLocal)
            if (hostOf(it) == null) throw OAuthException("bad_provider", "endereço inválido: ${it.take(80)}")
        }
        if (p.clientId.isBlank() || p.clientId.length > 300) throw OAuthException("bad_provider", "client_id obrigatório (registre o app no provedor; o Quil não inventa credenciais)")
        if (p.apiHosts.isEmpty() || p.apiHosts.size > 20) throw OAuthException("bad_provider", "declare de 1 a 20 hosts de API")
        p.apiHosts.forEach { if (!validApiHost(it, p.allowHttpLocal)) throw OAuthException("bad_provider", "host de API inválido ou amplo demais: \"${it.take(60)}\"") }
        val tokenHost = hostOf(p.tokenEndpoint)
        if (tokenHost != hostOf(p.authorizationEndpoint) && tokenHost != hostOf(p.issuer)) {
            throw OAuthException("bad_provider", "o endpoint de token ($tokenHost) precisa estar no mesmo servidor da autorização ou do emissor")
        }
    }

    /** Texto seguro para diálogos (sem quebras nem caracteres de controle). */
    fun clean(s: String, max: Int = 60) = s.filter { it >= ' ' && it != ' ' && it != ' ' && !Character.isISOControl(it) }.take(max)

    // ------------------------------------------------------------------ provedores

    fun providers(c: Context): List<Provider> =
        JSONArray(prefs(c).getString("providers", null) ?: "[]").let { a -> (0 until a.length()).map { Provider.fromJson(a.getJSONObject(it)) } }

    fun providerByKey(c: Context, key: String) = providers(c).firstOrNull { it.key == key }

    /** Provedor visível para um app: o dele (mesmo id) ou um do Quil. */
    fun providerFor(c: Context, appId: String, id: String) = providers(c).firstOrNull { it.id == id && it.owner == appId } ?: providers(c).firstOrNull { it.id == id && it.owner == null }

    /** Grava um provedor novo. Nunca substitui: mesmo id e mesmo dono só passa se a definição for idêntica. */
    fun addProvider(c: Context, p: Provider, clientSecret: String? = null): Provider = synchronized(lock) {
        validate(p)
        val existing = providerByKey(c, p.key)
        if (existing != null) {
            if (existing.fingerprint() != p.fingerprint()) throw OAuthException("provider_exists", "já existe um provedor \"${p.id}\" com outra definição; ele não é substituído")
            return existing
        }
        prefs(c).edit().putString("providers", JSONArray((providers(c) + p).map { it.toJson() }).toString()).commit()
        if (!clientSecret.isNullOrEmpty()) vault(c).set("client:${p.key}", clientSecret, SecretPolicy(hosts = listOfNotNull(hostOf(p.tokenEndpoint)), exportable = false))
        p
    }

    /** Provedores internos (Google) entram sem as regras de app. */
    fun ensureBuiltIn(c: Context, p: Provider) = synchronized(lock) {
        val list = providers(c)
        if (list.none { it.key == p.key && it.fingerprint() == p.fingerprint() }) {
            prefs(c).edit().putString("providers", JSONArray((list.filterNot { it.key == p.key } + p).map { it.toJson() }).toString()).commit()
        }
    }

    fun removeProvider(c: Context, key: String): Boolean = synchronized(lock) {
        if (connections(c).any { it.providerKey == key }) return false
        prefs(c).edit().putString("providers", JSONArray(providers(c).filterNot { it.key == key }.map { it.toJson() }).toString()).commit()
        runCatching { vault(c).delete("client:$key") }
        true
    }

    /** OIDC Discovery: lê /.well-known/openid-configuration e confere que o emissor é o pedido. */
    suspend fun discover(issuer: String, allowHttpLocal: Boolean): JSONObject = withContext(Dispatchers.IO) {
        Endpoint.check(issuer, allowHttpLocal)
        val client = if (allowHttpLocal) localHttp else publicHttp
        val doc = getJson(client, issuer.trimEnd('/') + "/.well-known/openid-configuration")
        if (doc.optString("issuer").trimEnd('/') != issuer.trimEnd('/')) throw OAuthException("bad_issuer", "a configuração publicada é de outro emissor")
        doc
    }

    // ------------------------------------------------------------------ conexões

    fun connections(c: Context): List<Connection> =
        JSONArray(prefs(c).getString("connections", null) ?: "[]").let { a -> (0 until a.length()).map { Connection.fromJson(a.getJSONObject(it)) } }

    fun connection(c: Context, id: String) = connections(c).firstOrNull { it.id == id }

    fun connectionsOf(c: Context, appId: String) = connections(c).filter { it.appId == appId }

    private fun putConnection(c: Context, conn: Connection) = synchronized(lock) {
        prefs(c).edit().putString("connections", JSONArray((connections(c).filterNot { it.id == conn.id } + conn).map { it.toJson() }).toString()).commit()
    }

    private fun dropConnection(c: Context, id: String) = synchronized(lock) {
        prefs(c).edit().putString("connections", JSONArray(connections(c).filterNot { it.id == id }.map { it.toJson() }).toString()).remove("exp:$id").commit()
        runCatching { vault(c).delete("access:$id") }
        runCatching { vault(c).delete("refresh:$id") }
    }

    /** App removido do Quil: apaga as contas e provedores dele (só neste aparelho; sem rede durante a remoção). */
    fun forgetApp(c: Context, appId: String) {
        connectionsOf(c, appId).forEach { dropConnection(c, it.id) }
        synchronized(lock) {
            providers(c).filter { it.owner == appId }.forEach { p -> runCatching { vault(c).delete("client:${p.key}") } }
            prefs(c).edit().putString("providers", JSONArray(providers(c).filterNot { it.owner == appId }.map { it.toJson() }).toString()).commit()
        }
    }

    /** Hosts no formato do cofre: ".x.com" vira "x.com" e "*.x.com". */
    private fun vaultHosts(list: List<String>) = list.flatMap { h -> if (h.startsWith(".")) listOf(h.removePrefix("."), "*$h") else listOf(h) }.distinct()

    /** Destinos fixados na conexão: access → API + userinfo + revogação; refresh → token + revogação. */
    fun hostsFor(p: Provider): Pair<List<String>, List<String>> {
        val extra = listOfNotNull(hostOf(p.userinfoEndpoint), hostOf(p.revocationEndpoint))
        return vaultHosts(p.apiHosts + extra) to listOfNotNull(hostOf(p.tokenEndpoint), hostOf(p.revocationEndpoint)).distinct()
    }

    private fun storeTokens(c: Context, conn: Connection, access: String, refresh: String?, expiresIn: Long) {
        vault(c).set("access:${conn.id}", access, SecretPolicy(hosts = conn.hosts, exportable = false))
        if (refresh != null) vault(c).set("refresh:${conn.id}", refresh, SecretPolicy(hosts = conn.tokenHosts, exportable = false))
        prefs(c).edit().putLong("exp:${conn.id}", System.currentTimeMillis() + expiresIn.coerceIn(30, 86_400) * 1000).commit()
    }

    private fun hasTokens(c: Context, connId: String) = vault(c).info("access:$connId") != null

    /** Conexões de fora do OAuth do Quil (Google pelo Play services). */
    fun storeExternal(c: Context, conn: Connection, access: String, expiresIn: Long) {
        putConnection(c, conn)
        storeTokens(c, conn, access, null, expiresIn)
    }

    // ------------------------------------------------------------------ conectar (navegador do sistema + PKCE)

    suspend fun connect(c: Context, appId: String, p: Provider, scopes: List<String>, loginHint: String? = null, timeoutMs: Long = 5 * 60_000): Connection {
        val wanted = (if (scopes.isEmpty()) p.scopes else scopes).let { if (p.oidc && "openid" !in it) listOf("openid") + it else it }.distinct()
        purgeExpired()
        val state = OAuthCore.randomToken()
        val verifier = OAuthCore.pkceVerifier()
        val nonce = OAuthCore.randomToken()
        val redirect = redirectUri(c)
        val done = CompletableDeferred<Connection>()
        pending[state] = Pending(appId, p, verifier, nonce, redirect, wanted, System.currentTimeMillis(), done)
        val url = Uri.parse(p.authorizationEndpoint).buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", p.clientId)
            .appendQueryParameter("redirect_uri", redirect)
            .appendQueryParameter("scope", wanted.joinToString(" "))
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", OAuthCore.pkceChallenge(verifier))
            .appendQueryParameter("code_challenge_method", "S256")
            .apply { if (p.oidc) appendQueryParameter("nonce", nonce) }
            .apply { loginHint?.let { appendQueryParameter("login_hint", it) } }
            .build()
        withContext(Dispatchers.Main) { browser(c.applicationContext, url) }
        return try {
            withTimeout(timeoutMs) { done.await() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw OAuthException("timeout", "a autorização não voltou a tempo")
        } finally {
            pending.remove(state)
        }
    }

    private fun purgeExpired() {
        val now = System.currentTimeMillis()
        pending.entries.removeIf { now - it.value.created > PENDING_TTL_MS }
    }

    private fun reject(why: String, p: Pending?, code: String = "rejected") {
        synchronized(rejectionLog) {
            rejectionLog.addLast(why)
            while (rejectionLog.size > 50) rejectionLog.removeFirst()
        }
        p?.result?.completeExceptionally(OAuthException(code, why))
    }

    /** Retorno do navegador (OAuthRedirectActivity). Tudo que não confere é recusado e registrado. */
    suspend fun complete(c: Context, uri: Uri) {
        val state = uri.getQueryParameter("state")
        val p = state?.let { pending.remove(it) }
        if (p == null) return reject("state desconhecido, expirado ou já usado", null)
        if (System.currentTimeMillis() - p.created > PENDING_TTL_MS) return reject("autorização expirada", p)
        if (!OAuthCore.sameRedirect(URI(uri.toString()), URI(p.redirect))) return reject("retorno em endereço diferente do registrado", p)
        // RFC 9207: se o provedor diz quem emitiu a resposta, tem de ser o provedor desta tentativa (defesa contra mix-up)
        uri.getQueryParameter("iss")?.let { iss -> if (p.provider.issuer != null && iss.trimEnd('/') != p.provider.issuer.trimEnd('/')) return reject("resposta de outro emissor (iss)", p) }
        uri.getQueryParameter("error")?.let { return reject("o provedor recusou: ${clean(it, 60)} ${clean(uri.getQueryParameter("error_description") ?: "", 160)}".trim(), p) }
        val code = uri.getQueryParameter("code") ?: return reject("retorno sem code", p)
        try {
            val conn = withContext(Dispatchers.IO) { exchange(c, p, code) }
            p.result.complete(conn)
        } catch (e: OAuthException) {
            // sem rede ninguém recusou nada: o app pode tentar de novo
            if (e.code == "network_error" || e.code == "timeout") reject("a conexão caiu ao terminar o login: ${e.message}", p, e.code) else reject("${e.code}: ${e.message}", p)
        } catch (e: Exception) {
            reject("falha na troca do código: ${e.javaClass.simpleName}", p)
        }
    }

    private fun exchange(c: Context, p: Pending, code: String): Connection {
        val prov = p.provider
        val client = http(prov)
        val form = FormBody.Builder().add("grant_type", "authorization_code").add("code", code).add("redirect_uri", p.redirect)
            .add("client_id", prov.clientId).add("code_verifier", p.verifier)
        clientSecret(c, prov)?.let { form.add("client_secret", it) }
        val tokens = postJson(client, prov.tokenEndpoint, form.build())
        val access = tokens.optString("access_token").takeIf { it.isNotEmpty() } ?: throw OAuthException("bad_token", "resposta sem access_token")
        if (!tokens.optString("token_type", "Bearer").equals("Bearer", ignoreCase = true)) throw OAuthException("bad_token", "token_type não suportado")
        var subject: String? = null
        var email: String? = null
        var name: String? = null
        if (prov.oidc) {
            val idToken = tokens.optString("id_token").takeIf { it.isNotEmpty() } ?: throw OAuthException("bad_id_token", "provedor OIDC sem id_token")
            val jwt = OAuthCore.parseJwt(idToken)
            OAuthCore.verifySignature(jwt, getJson(client, prov.jwksUri!!))
            OAuthCore.checkClaims(jwt.claims, prov.issuer!!, prov.clientId, p.nonce, System.currentTimeMillis() / 1000)
            subject = jwt.claims.optString("sub").takeIf { it.isNotEmpty() } ?: throw OAuthException("bad_id_token", "id_token sem sub")
            email = jwt.claims.optString("email").takeIf { it.isNotEmpty() }
            name = jwt.claims.optString("name").takeIf { it.isNotEmpty() }
        }
        if (prov.userinfoEndpoint != null && (email == null || subject == null)) {
            runCatching { getJson(client, prov.userinfoEndpoint, access) }.getOrNull()?.let { u ->
                // userinfo de outro usuário (sub diferente do id_token) é recusado (OIDC Core §5.3.2)
                if (subject != null && u.optString("sub") != subject) throw OAuthException("bad_userinfo", "userinfo de outro usuário")
                subject = subject ?: u.optString("sub").takeIf { it.isNotEmpty() }
                email = email ?: u.optString("email").takeIf { it.isNotEmpty() }
                name = name ?: u.optString("name").takeIf { it.isNotEmpty() }
            }
        }
        val granted = tokens.optString("scope").takeIf { it.isNotBlank() }?.split(' ')?.filter { it.isNotBlank() } ?: p.scopes
        // Reautenticação do MESMO app, mesmo provedor e mesmo usuário: mantém o handle
        val existing = if (subject != null) connectionsOf(c, p.appId).firstOrNull { it.providerKey == prov.key && it.subject == subject } else null
        val (hosts, tokenHosts) = hostsFor(prov)
        val conn = Connection(existing?.id ?: ("acc_" + OAuthCore.randomToken(12)), p.appId, prov.key, prov.fingerprint(), subject ?: "desconhecido",
            email?.let { clean(it, 200) }, name?.let { clean(it, 100) }, granted, hosts, tokenHosts, existing?.createdAt ?: System.currentTimeMillis())
        if (existing != null) runCatching { vault(c).delete("refresh:${existing.id}") }
        putConnection(c, conn)
        storeTokens(c, conn, access, tokens.optString("refresh_token").takeIf { it.isNotEmpty() }, tokens.optLong("expires_in", 3600))
        return conn
    }

    private fun clientSecret(c: Context, p: Provider): String? =
        hostOf(p.tokenEndpoint)?.let { h -> runCatching { vault(c).useFor("client:${p.key}", h) }.getOrNull() }

    // ------------------------------------------------------------------ chamadas intermediadas

    class ApiResponse(val status: Int, val headers: JSONObject, val body: ByteArray, val contentType: String?)

    /** O app só usa a própria conexão, com o provedor ainda igual ao do login. */
    fun owned(c: Context, appId: String, connectionId: String): Pair<Connection, Provider> {
        val conn = connection(c, connectionId)?.takeIf { it.appId == appId } ?: throw OAuthException("not_authorized", "esta conta não é deste app")
        val p = providerByKey(c, conn.providerKey) ?: throw OAuthException("disconnected", "o provedor desta conta foi removido")
        if (conn.providerHash.isNotEmpty() && conn.providerHash != p.fingerprint()) throw OAuthException("provider_changed", "o provedor mudou depois do login: conecte de novo")
        return conn to p
    }

    suspend fun accessToken(c: Context, conn: Connection, p: Provider, host: String, forceRefresh: Boolean = false,
                            external: (suspend (Connection) -> Pair<String, Long>)? = null): String {
        if (!hasTokens(c, conn.id)) throw OAuthException("disconnected", "conta desconectada; conecte de novo")
        val valid = !forceRefresh && prefs(c).getLong("exp:${conn.id}", 0) > System.currentTimeMillis() + 60_000
        if (valid) return vault(c).useFor("access:${conn.id}", host)
        if (external != null) {
            val (access, exp) = external(conn)
            storeTokens(c, conn, access, null, exp)
            return vault(c).useFor("access:${conn.id}", host)
        }
        val tokenHost = hostOf(p.tokenEndpoint) ?: throw OAuthException("bad_provider", "endpoint de token inválido")
        val refresh = runCatching { vault(c).useFor("refresh:${conn.id}", tokenHost) }.getOrNull()
            ?: throw OAuthException("reauth", "a sessão venceu e o provedor não deu refresh_token: conecte de novo")
        val form = FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh).add("client_id", p.clientId)
        clientSecret(c, p)?.let { form.add("client_secret", it) }
        val r = withContext(Dispatchers.IO) {
            try { postJson(http(p), p.tokenEndpoint, form.build()) } catch (e: OAuthException) {
                if (e.code == "invalid_grant") throw OAuthException("reauth", "o provedor recusou a renovação (acesso revogado?): conecte de novo")
                throw e
            }
        }
        val access = r.optString("access_token").takeIf { it.isNotEmpty() } ?: throw OAuthException("bad_token", "renovação sem access_token")
        storeTokens(c, conn, access, r.optString("refresh_token").takeIf { it.isNotEmpty() }, r.optLong("expires_in", 3600))
        return vault(c).useFor("access:${conn.id}", host)
    }

    /**
     * Chamada de API em nome do app: só a conexão DO app, só https (http só em provedor local), só os hosts fixados na
     * conexão, sem seguir redirecionamentos (um 3xx volta ao app, sem token) e com DNS conferido. 401 renova uma vez.
     */
    suspend fun fetch(c: Context, appId: String, connectionId: String, url: String, method: String, headers: Map<String, String>, body: ByteArray?,
                      external: (suspend (Connection) -> Pair<String, Long>)? = null): ApiResponse {
        val (conn, p) = owned(c, appId, connectionId)
        val target = url.toHttpUrlOrNull() ?: throw OAuthException("bad_args", "URL inválida")
        val local = p.allowHttpLocal && !target.isHttps
        if (!target.isHttps && !local) throw OAuthException("insecure", "só https")
        if (local) Endpoint.check(url, true)
        val host = target.host
        if (!SecretPolicy(hosts = conn.hosts).allowsHost(host)) throw OAuthException("host_not_allowed", "a conta só pode chamar: ${p.apiHosts.joinToString()}")
        val m = method.uppercase()
        if (m !in setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")) throw OAuthException("bad_args", "método HTTP inválido")
        val forbidden = setOf("authorization", "cookie", "host", "proxy-authorization", "connection", "transfer-encoding", "content-length")
        suspend fun once(force: Boolean): ApiResponse {
            val token = accessToken(c, conn, p, host, force, external)
            val b = Request.Builder().url(target)
            headers.forEach { (k, v) ->
                if (k.lowercase() !in forbidden && k.length <= 100 && v.length <= 8192 && k.none { it.isISOControl() } && v.none { it == '\r' || it == '\n' }) b.header(k, v)
            }
            b.header("Authorization", "Bearer $token")
            val ct = headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value
            b.method(m, if (m == "GET" || m == "HEAD") null else (body ?: ByteArray(0)).toRequestBody(ct?.toMediaTypeOrNull()))
            return withContext(Dispatchers.IO) {
                http(p).newCall(b.build()).execute().use { r ->
                    val bytes = r.body?.byteStream()?.use { s -> readLimited(s, MAX_RESPONSE) } ?: ByteArray(0)
                    val h = JSONObject()
                    r.headers.names().forEach { n -> if (n.lowercase() != "set-cookie") h.put(n.lowercase(), r.headers(n).joinToString(", ")) }
                    ApiResponse(r.code, h, bytes, r.header("Content-Type"))
                }
            }
        }
        return online {
            val first = once(false)
            if (first.status == 401) once(true) else first
        }
    }

    private fun readLimited(s: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            if (out.size() + n > max) throw OAuthException("too_large", "resposta maior que ${max / 1048576} MB")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Desconecta: revoga no provedor (RFC 7009, quando houver endpoint) e apaga tokens e a conta. */
    suspend fun disconnect(c: Context, connectionId: String): JSONObject {
        val conn = connection(c, connectionId) ?: throw OAuthException("not_found", "conta não encontrada")
        val p = providerByKey(c, conn.providerKey)
        var revoked = false
        var note: String? = null
        val revHost = hostOf(p?.revocationEndpoint)
        val token = revHost?.let { h -> runCatching { vault(c).useFor("refresh:${conn.id}", h) }.getOrNull() ?: runCatching { vault(c).useFor("access:${conn.id}", h) }.getOrNull() }
        if (p?.revocationEndpoint != null && token != null) {
            revoked = withContext(Dispatchers.IO) {
                runCatching {
                    val form = FormBody.Builder().add("token", token).add("client_id", p.clientId)
                    clientSecret(c, p)?.let { form.add("client_secret", it) }
                    http(p).newCall(Request.Builder().url(p.revocationEndpoint).post(form.build()).build()).execute().use { it.isSuccessful }
                }.getOrElse { note = "falha de rede ao revogar"; false }
            }
        } else note = "o provedor não publica endpoint de revogação: o acesso foi apagado só deste aparelho"
        dropConnection(c, conn.id)
        return JSONObject().put("disconnected", true).put("revokedAtProvider", revoked).put("note", note ?: JSONObject.NULL)
    }

    // ------------------------------------------------------------------ HTTP

    private inline fun <T> online(block: () -> T): T = try { block() } catch (e: java.io.IOException) { val n = lost(e); throw OAuthException(n.code, n.message.orEmpty()) }

    private fun getJson(client: OkHttpClient, url: String, bearer: String? = null): JSONObject = online {
        val b = Request.Builder().url(url).header("Accept", "application/json")
        bearer?.let { b.header("Authorization", "Bearer $it") }
        client.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw OAuthException("http_${r.code}", "o servidor respondeu ${r.code}")
            val text = String(readLimited(r.body!!.byteStream(), MAX_JSON_BYTES), Charsets.UTF_8)
            return runCatching { JSONObject(text) }.getOrNull() ?: throw OAuthException("bad_response", "a resposta de ${hostOf(url)} não é JSON")
        }
    }

    private fun postJson(client: OkHttpClient, url: String, form: FormBody): JSONObject = online {
        client.newCall(Request.Builder().url(url).header("Accept", "application/json").post(form).build()).execute().use { r ->
            val text = r.body?.byteStream()?.let { String(readLimited(it, MAX_JSON_BYTES), Charsets.UTF_8) }.orEmpty()
            val o = runCatching { JSONObject(text) }.getOrNull()
            if (!r.isSuccessful) throw OAuthException(o?.optString("error")?.takeIf { Regex("[a-z_]{1,40}").matches(it) } ?: "http_${r.code}",
                clean(o?.optString("error_description").orEmpty(), 200).ifEmpty { "o servidor de token respondeu ${r.code}" })
            return o ?: throw OAuthException("bad_response", "resposta do token não é JSON")
        }
    }

    /** Abre uma página oficial de login na mesma aba do navegador, que fecha sozinha quando o Quil volta à frente. */
    internal fun openPage(c: Context, url: String) = browser(c, Uri.parse(url))

    private fun openBrowser(c: Context, uri: Uri) {
        // Navegador do sistema numa Custom Tab, pela OAuthFlowActivity (que fecha a aba no retorno). Nunca um WebView do Quil.
        c.startActivity(Intent(c, OAuthFlowActivity::class.java).putExtra(OAuthFlowActivity.EXTRA_URL, uri.toString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
