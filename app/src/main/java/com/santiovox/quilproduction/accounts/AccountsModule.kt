package com.santiovox.quilproduction.accounts

import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.BridgeContext
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.BridgeMethod
import com.santiovox.quilproduction.runtime.NetAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * `Quil.accounts` (V5 §32–35): contas por handle opaco. Cada conta conectada pertence ao app que a conectou (login,
 * tokens e escopos próprios); o app só vê e usa as dele. Provedores propostos por app ficam no espaço do app, nunca
 * substituem outro e só entram com confirmação mostrando todos os servidores envolvidos.
 */
object AccountsModule {
    private fun fail(e: OAuthException): Nothing = throw BridgeException(
        when (e.code) {
            "not_authorized" -> "permission_denied"
            "host_not_allowed", "insecure" -> "network_blocked"
            else -> e.code
        }, e.message ?: e.code,
    )

    private inline fun <T> guard(block: () -> T): T = try { block() } catch (e: OAuthException) { fail(e) }

    private fun strings(a: JSONArray?, max: Int = 50) = a?.let { arr -> (0 until minOf(arr.length(), max)).map { arr.getString(it) } }.orEmpty()

    private fun describe(conn: OAuthGateway.Connection): JSONObject = JSONObject().put("id", conn.id).put("provider", conn.providerKey.substringAfterLast('/'))
        .put("email", conn.email ?: JSONObject.NULL).put("name", conn.name ?: JSONObject.NULL).put("scopes", JSONArray(conn.scopes))
        .put("grantedScopes", JSONArray(conn.scopes)).put("createdAt", conn.createdAt).put("kind", conn.kind)

    /** Renovação silenciosa do Google com os escopos DESTE app (nunca a união de apps). */
    private fun googleRenew(ctx: BridgeContext): suspend (OAuthGateway.Connection) -> Pair<String, Long> = { conn ->
        val t = GoogleAccounts.authorize(ctx.services.context, null, conn.email?.let { android.accounts.Account(it, "com.google") }, conn.scopes)
        t.access to 3300L
    }

    private suspend fun requireLocal(ctx: BridgeContext) {
        if (!ctx.gate.check(QuilPermission.NETWORK_LOCAL)) throw BridgeException("permission_denied", "provedor na rede local exige a permissão network.local", QuilPermission.NETWORK_LOCAL.id)
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        // Os provedores DESTE app + os do Quil (sem segredos).
        m["accounts.providers"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            JSONObject().put("providers", JSONArray(OAuthGateway.providers(c).filter { it.owner == ctx.app.id || it.owner == null }.map { p ->
                JSONObject().put("id", p.id).put("name", p.name).put("oidc", p.oidc).put("scopes", JSONArray(p.scopes)).put("apiHosts", JSONArray(p.apiHosts))
                    .put("byApp", p.owner != null)
            })).put("google", JSONObject().put("playServices", GoogleAccounts.playServicesStatus(c) == 0).put("scopes", JSONArray(GoogleAccounts.SCOPES.keys.toList())))
                .put("redirectUri", OAuthGateway.redirectUri(c))
        }

        // Só as contas que ESTE app conectou.
        m["accounts.list"] = BridgeMethod { ctx, _ ->
            JSONObject().put("accounts", JSONArray(OAuthGateway.connectionsOf(ctx.services.context, ctx.app.id).map { describe(it) }))
        }

        // Seletor de contas do Android: devolve só a conta que o usuário escolher.
        m["accounts.chooseDevice"] = BridgeMethod { ctx, p ->
            val types = strings(p.optJSONArray("types"), 5).ifEmpty { listOf("com.google") }.toTypedArray()
            val acc = withContext(Dispatchers.Main.immediate) { GoogleAccounts.chooseDeviceAccount(ctx.services.host, types) }
                ?: throw BridgeException("cancelled", "nenhuma conta escolhida")
            ctx.audit("accounts", "conta do aparelho escolhida (${acc.type})")
            JSONObject().put("name", acc.name).put("type", acc.type)
        }

        // Provedor proposto pelo app: confirmação mostrando TODOS os servidores; a descoberta OIDC só acontece depois do "sim".
        m["accounts.addProvider"] = BridgeMethod(QuilPermission.NETWORK_INTERNET) { ctx, p ->
            val c = ctx.services.context
            val id = p.optString("id")
            if (id == GoogleAccounts.PROVIDER) throw BridgeException("bad_args", "\"google\" é reservado (use accounts.connect com provider: 'google')")
            val issuer = p.optString("issuer").takeIf { it.isNotBlank() }
            val allowHttp = p.optBoolean("allowHttpLocal", false)
            if (allowHttp) requireLocal(ctx)
            val apiHosts = strings(p.optJSONArray("apiHosts"), 20)
            fun host(u: String?) = u?.let { runCatching { java.net.URI(it).host }.getOrNull() }
            val declared = listOfNotNull(issuer, p.optString("authorizationEndpoint").takeIf { it.isNotBlank() }, p.optString("tokenEndpoint").takeIf { it.isNotBlank() })
                .mapNotNull { host(it) }.distinct()
            val name = OAuthGateway.clean(p.optString("name", id).ifBlank { id })
            val ok = withContext(Dispatchers.Main.immediate) {
                ctx.services.host.confirm("Adicionar provedor de contas?",
                    "«${OAuthGateway.clean(ctx.app.name)}» quer cadastrar o provedor «$name», definido pelo próprio app.\n" +
                        "Login e tokens em: ${declared.joinToString { OAuthGateway.clean(it, 80) }}\n" +
                        "O token de acesso poderá ser enviado a: ${apiHosts.joinToString { OAuthGateway.clean(it, 80) }}\n" +
                        "Só este app usará esse provedor. Nenhuma conta é conectada agora.", "Adicionar")
            }
            if (!ok) throw BridgeException("permission_denied", "o usuário recusou o provedor")
            NetAccess.throttle(ctx.app.id)
            val doc = issuer?.let { guard { OAuthGateway.discover(it, allowHttp) } }
            fun field(n: String, docKey: String) = p.optString(n).takeIf { it.isNotBlank() } ?: doc?.optString(docKey)?.takeIf { it.isNotBlank() }
            val provider = OAuthGateway.Provider(
                id = id, name = name, issuer = issuer,
                authorizationEndpoint = field("authorizationEndpoint", "authorization_endpoint") ?: throw BridgeException("bad_args", "authorizationEndpoint (ou issuer com descoberta)"),
                tokenEndpoint = field("tokenEndpoint", "token_endpoint") ?: throw BridgeException("bad_args", "tokenEndpoint (ou issuer com descoberta)"),
                revocationEndpoint = field("revocationEndpoint", "revocation_endpoint"), userinfoEndpoint = field("userinfoEndpoint", "userinfo_endpoint"),
                jwksUri = field("jwksUri", "jwks_uri"), clientId = p.optString("clientId"), scopes = strings(p.optJSONArray("scopes")),
                apiHosts = apiHosts, allowHttpLocal = allowHttp, owner = ctx.app.id,
            )
            // a descoberta não pode trocar o servidor de login/token que o usuário viu
            val seen = declared.toSet()
            listOfNotNull(provider.authorizationEndpoint, provider.tokenEndpoint).forEach { u ->
                if (host(u) !in seen) throw BridgeException("bad_provider", "a configuração publicada usa outro servidor (${OAuthGateway.clean(host(u) ?: "?", 80)})")
            }
            guard { OAuthGateway.addProvider(c, provider, p.optString("clientSecret").takeIf { it.isNotBlank() }) }
            ctx.audit("accounts", "provedor ${provider.id} cadastrado pelo app")
            JSONObject().put("id", provider.id).put("oidc", provider.oidc)
        }

        // Conecta uma conta PARA ESTE APP (ou reutiliza uma conexão dele mesmo que já cubra os escopos).
        m["accounts.connect"] = BridgeMethod(QuilPermission.NETWORK_INTERNET) { ctx, p ->
            val c = ctx.services.context
            val providerId = p.optString("provider")
            val scopes = strings(p.optJSONArray("scopes"))
            val conn: OAuthGateway.Connection = if (providerId == GoogleAccounts.PROVIDER) {
                val appScopes = GoogleAccounts.expand(scopes.ifEmpty { listOf("email") } + "email")
                val account = p.optString("account").takeIf { it.contains('@') }?.let { android.accounts.Account(it, "com.google") }
                    ?: withContext(Dispatchers.Main.immediate) { GoogleAccounts.chooseDeviceAccount(ctx.services.host) }
                    ?: throw BridgeException("cancelled", "nenhuma conta escolhida")
                val ok = withContext(Dispatchers.Main.immediate) {
                    ctx.services.host.confirm("Usar conta Google?", "«${OAuthGateway.clean(ctx.app.name)}» quer usar ${OAuthGateway.clean(account.name, 120)} com: " +
                        "${scopes.ifEmpty { listOf("email") }.joinToString { OAuthGateway.clean(it, 60) }}.\nO app não recebe senha nem token; o Quil faz as chamadas por ele.", "Continuar")
                }
                if (!ok) throw BridgeException("permission_denied", "o usuário recusou")
                val t = guard { withContext(Dispatchers.Main.immediate) { GoogleAccounts.authorize(c, ctx.services.host, account, appScopes) } }
                OAuthGateway.ensureBuiltIn(c, GoogleAccounts.provider)
                val existing = OAuthGateway.connectionsOf(c, ctx.app.id).firstOrNull { it.providerKey == GoogleAccounts.PROVIDER && it.email == account.name }
                val (hosts, tokenHosts) = OAuthGateway.hostsFor(GoogleAccounts.provider)
                // só os escopos deste app, os mesmos usados na renovação
                val conn = OAuthGateway.Connection(existing?.id ?: ("acc_" + OAuthCore.randomToken(12)), ctx.app.id, GoogleAccounts.PROVIDER,
                    GoogleAccounts.provider.fingerprint(), account.name, account.name, null, t.scopes.ifEmpty { appScopes }, hosts, tokenHosts,
                    existing?.createdAt ?: System.currentTimeMillis(), "google-play")
                OAuthGateway.storeExternal(c, conn, t.access, 3300)
                conn
            } else {
                val provider = OAuthGateway.providerFor(c, ctx.app.id, providerId) ?: throw BridgeException("not_found", "provedor não configurado: ${OAuthGateway.clean(providerId)}")
                if (provider.allowHttpLocal) requireLocal(ctx)
                val wanted = scopes.ifEmpty { provider.scopes }
                val reuse = p.optString("account").takeIf { it.isNotBlank() }?.let { OAuthGateway.connection(c, it) }
                    ?.takeIf { it.appId == ctx.app.id && it.providerKey == provider.key && OAuthCore.scopesWithin(wanted, it.scopes) }
                if (reuse != null) reuse else {
                    val ok = withContext(Dispatchers.Main.immediate) {
                        ctx.services.host.confirm("Conectar conta?", "«${OAuthGateway.clean(ctx.app.name)}» quer conectar uma conta de «${OAuthGateway.clean(provider.name)}» " +
                            "com: ${wanted.joinToString { OAuthGateway.clean(it, 60) }}.\nLogin no navegador do sistema; o token só vai para: " +
                            "${provider.apiHosts.joinToString { OAuthGateway.clean(it, 80) }}.", "Continuar no navegador")
                    }
                    if (!ok) throw BridgeException("permission_denied", "o usuário recusou")
                    NetAccess.throttle(ctx.app.id)
                    guard { OAuthGateway.connect(c, ctx.app.id, provider, wanted, p.optString("loginHint").takeIf { it.isNotBlank() }?.let { OAuthGateway.clean(it, 200) }) }
                }
            }
            ctx.audit("accounts", "conta ${conn.providerKey.substringAfterLast('/')} conectada (${conn.scopes.size} escopo(s))")
            describe(conn)
        }

        // Chamada intermediada: o Quil injeta o token. Corpo e resposta em bytes (quadro binário ou base64).
        m["accounts.fetch"] = BridgeMethod(QuilPermission.NETWORK_INTERNET) { ctx, p ->
            val c = ctx.services.context
            val id = p.optString("account")
            // handles são aleatórios (não dá para adivinhar): distinguir "não existe" de "é de outro app" não vaza nada útil
            val found = OAuthGateway.connection(c, id) ?: throw BridgeException("not_found", "conta não encontrada (desconectada?)")
            val conn = found.takeIf { it.appId == ctx.app.id } ?: throw BridgeException("permission_denied", "esta conta não é deste app")
            val headers = p.optJSONObject("headers")?.let { h -> h.keys().asSequence().take(50).associateWith { h.optString(it) } }.orEmpty()
            val body = if (p.has("body") && !p.isNull("body")) ctx.bytes(p.get("body")) else null
            NetAccess.throttle(ctx.app.id)
            val r = guard {
                OAuthGateway.fetch(c, ctx.app.id, id, p.optString("url"), p.optString("method", "GET"), headers, body,
                    if (conn.kind == "google-play") googleRenew(ctx) else null)
            }
            JSONObject().put("status", r.status).put("headers", r.headers).put("contentType", r.contentType ?: JSONObject.NULL).put("body", ctx.blob(r.body))
        }

        // O app abre mão da conta: revoga e apaga (a conta é só dele).
        m["accounts.release"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context
            val conn = OAuthGateway.connection(c, p.optString("account"))?.takeIf { it.appId == ctx.app.id } ?: throw BridgeException("not_found", "conta não encontrada")
            val r = guard { OAuthGateway.disconnect(c, conn.id) }
            r.put("released", true)
        }

        // Desconectar (revoga no provedor): o usuário confirma.
        m["accounts.disconnect"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context
            val conn = OAuthGateway.connection(c, p.optString("account"))?.takeIf { it.appId == ctx.app.id } ?: throw BridgeException("not_found", "conta não encontrada")
            val ok = withContext(Dispatchers.Main.immediate) {
                ctx.services.host.confirm("Desconectar conta?", "Desconectar ${OAuthGateway.clean(conn.email ?: conn.name ?: conn.id, 120)} deste app e revogar o acesso no provedor?", "Desconectar")
            }
            if (!ok) throw BridgeException("permission_denied", "o usuário recusou")
            val r = guard { OAuthGateway.disconnect(c, conn.id) }
            ctx.audit("accounts", "conta ${conn.providerKey.substringAfterLast('/')} desconectada")
            r
        }
    }
}
