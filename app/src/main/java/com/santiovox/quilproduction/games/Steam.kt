package com.santiovox.quilproduction.games

import android.content.Context
import com.santiovox.quilproduction.accounts.OAuthGateway
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.KeystoreVaultKeys
import com.santiovox.quilproduction.runtime.SecretPolicy
import com.santiovox.quilproduction.runtime.SecretVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

class SteamException(val code: String, message: String) : Exception(message)

/** Uma conta da Steam vinculada. O Quil só sabe quem é ([id]); [hasKey] = a pessoa pôs a chave dela da Web API, que dá a lista de jogos. */
data class SteamAccount(val id: String, val name: String, val avatar: String, val linkedAt: Long, val syncedAt: Long, val hasKey: Boolean)

/**
 * Steam (AD-08/AD-09). Quem a pessoa é vem do login oficial (OpenID, no navegador: a senha e o Steam Guard são digitados no site da Valve, nunca no
 * Quil). O OpenID só identifica; a lista de jogos vem da Web API, com a chave que a própria pessoa cria e o Quil guarda cifrada, presa a
 * `api.steampowered.com`. As fichas (capa, controle, selo do Deck) são públicas e não levam a identidade de ninguém.
 */
class Steam(private val context: Context, private val store: GameStore, private val endpoints: Endpoints = Endpoints()) {
    class Endpoints(val openId: String = "https://steamcommunity.com/openid/login", val api: String = "https://api.steampowered.com", val images: String = "https://shared.fastly.steamstatic.com/store_item_assets/")

    private val prefs = context.getSharedPreferences("steam", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).followRedirects(false).build()
    private val vault = SecretVault(File(context.filesDir, "steam/segredos.json").apply { parentFile?.mkdirs() }, "quil.steam.secrets", KeystoreVaultKeys)
    private val state = MutableStateFlow(accounts())
    val accountsFlow: StateFlow<List<SteamAccount>> = state

    // ------------------------------------------------------------------------------------------------ contas
    private fun raw(): JSONArray = runCatching { JSONArray(prefs.getString("contas", "[]")) }.getOrDefault(JSONArray())
    fun accounts(): List<SteamAccount> = raw().let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map {
        SteamAccount(it.getString("id"), it.optString("name").ifEmpty { it.getString("id") }, it.optString("avatar"), it.optLong("linkedAt"), it.optLong("syncedAt"), vault.info("chave:" + it.getString("id")) != null)
    }
    fun active(): SteamAccount? = accounts().let { all -> all.firstOrNull { it.id == prefs.getString("ativa", null) } ?: all.firstOrNull() }
    fun choose(id: String) { require(accounts().any { it.id == id }); prefs.edit().putString("ativa", id).apply(); refresh() }
    private fun refresh() { state.value = accounts() }

    private fun put(id: String, change: (JSONObject) -> Unit) = synchronized(this) {
        val a = raw(); val o = (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.getString("id") == id } ?: JSONObject().put("id", id).put("linkedAt", System.currentTimeMillis()).also { a.put(it) }
        change(o); prefs.edit().putString("contas", a.toString()).apply(); refresh()
    }

    /** Desvincula: apaga a chave, o nome e a lista desta conta. Jogos instalados, favoritos e saves ficam. */
    suspend fun disconnect(id: String) {
        vault.delete("chave:$id")
        synchronized(this) {
            val a = raw(); val left = JSONArray(); for (i in 0 until a.length()) if (a.getJSONObject(i).getString("id") != id) left.put(a.getJSONObject(i))
            prefs.edit().putString("contas", left.toString()).apply { if (prefs.getString("ativa", null) == id) remove("ativa") }.apply()
        }
        store.forgetAccount("steam:$id"); refresh()
    }

    /** Guarda a chave da Web API depois de a Steam a aceitar. */
    suspend fun setKey(id: String, key: String) {
        val clean = key.trim(); if (!Regex("[0-9A-Fa-f]{32}").matches(clean)) throw SteamException("bad_key", "A chave da Web API tem 32 letras e números. Copie de steamcommunity.com/dev/apikey.")
        profile(id, clean)
        vault.set("chave:$id", clean, SecretPolicy(listOf(endpoints.api.toHttpUrl().host), exportable = false)); refresh()
    }
    fun removeKey(id: String) { vault.delete("chave:$id"); refresh() }
    private fun key(id: String): String = try { vault.useFor("chave:$id", endpoints.api.toHttpUrl().host) } catch (e: BridgeException) { throw SteamException("no_key", "Falta a chave da Web API desta conta.") }

    // ------------------------------------------------------------------------------------------------ login
    @Volatile private var pending: ServerSocket? = null
    fun cancelLogin() { runCatching { pending?.close() } }

    /**
     * Abre o login oficial no navegador e espera a volta num endereço que só existe neste aparelho e só para este pedido. A resposta só vale depois
     * que a própria Steam confirma a assinatura (`check_authentication`). [open] mostra o endereço à pessoa.
     */
    suspend fun login(open: (String) -> Unit = { OAuthGateway.openPage(context, it) }, timeoutMs: Int = 10 * 60_000): SteamAccount = withContext(Dispatchers.IO) {
        cancelLogin()
        val nonce = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            pending = server; server.soTimeout = timeoutMs
            val realm = "http://127.0.0.1:${server.localPort}"; val back = "$realm/steam/$nonce"
            val ns = "http://specs.openid.net/auth/2.0"
            open(endpoints.openId.toHttpUrl().newBuilder().addQueryParameter("openid.ns", ns).addQueryParameter("openid.mode", "checkid_setup").addQueryParameter("openid.return_to", back).addQueryParameter("openid.realm", realm)
                .addQueryParameter("openid.identity", "$ns/identifier_select").addQueryParameter("openid.claimed_id", "$ns/identifier_select").build().toString())
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                val left = deadline - System.currentTimeMillis(); if (left <= 0) throw SteamException("expired", "O pedido de login passou do prazo. Comece de novo.")
                server.soTimeout = left.toInt()
                val s = try { runInterruptible { server.accept() } } catch (_: SocketTimeoutException) { continue } catch (e: IOException) { throw SteamException("cancelled", "Login cancelado.") }
                s.use {
                    it.soTimeout = 5000
                    val line = runCatching { it.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine() }.getOrNull().orEmpty()
                    val path = line.split(' ').getOrNull(1).orEmpty()
                    fun answer(status: String, title: String, text: String) = runCatching {
                        val body = PAGE.replace("{t}", title).replace("{x}", text).replace("{p}", context.packageName).toByteArray()
                        it.getOutputStream().apply { write("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
                    }
                    if (!line.startsWith("GET ") || path.substringBefore('?') != "/steam/$nonce") { answer("404 Not Found", "Nada aqui", ""); return@use }
                    try {
                        val id = verify(path.substringAfter('?', ""), back)
                        put(id) { }; prefs.edit().putString("ativa", id).apply(); refresh()
                        runCatching { publicProfile(id) }
                        answer("200 OK", "Conta vinculada", "Pode voltar ao Quil Production.")
                        return@withContext accounts().first { a -> a.id == id }
                    } catch (e: SteamException) { answer("200 OK", "Não deu certo", e.message.orEmpty()); throw e }
                }
            }
            @Suppress("UNREACHABLE_CODE") error("")
        }
    }

    /** Confere a volta do OpenID e devolve o SteamID. */
    private fun verify(query: String, back: String): String {
        val q = LinkedHashMap<String, String>()
        for (part in query.split('&')) { val k = URLDecoder.decode(part.substringBefore('='), "UTF-8"); if (k.startsWith("openid.") && q.put(k, URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")) != null) throw SteamException("bad_response", "Resposta repetida: login recusado.") }
        when (q["openid.mode"]) { "cancel" -> throw SteamException("denied", "Você não autorizou o vínculo."); "id_res" -> Unit; else -> throw SteamException("bad_response", "A Steam não confirmou o login.") }
        val signed = q["openid.signed"].orEmpty().split(',').toSet()
        if (!signed.containsAll(listOf("op_endpoint", "claimed_id", "identity", "return_to", "response_nonce", "assoc_handle"))) throw SteamException("bad_response", "A resposta não veio assinada por inteiro.")
        if (q["openid.op_endpoint"] != endpoints.openId || q["openid.return_to"] != back || q["openid.claimed_id"] != q["openid.identity"]) throw SteamException("bad_response", "A resposta é de outro pedido de login.")
        val id = Regex("https?://steamcommunity\\.com/openid/id/(7656119[0-9]{10})").matchEntire(q["openid.claimed_id"].orEmpty())?.groupValues?.get(1) ?: throw SteamException("bad_response", "A Steam devolveu uma identidade que o Quil não reconhece.")
        val form = FormBody.Builder().apply { q.forEach { (k, v) -> add(k, if (k == "openid.mode") "check_authentication" else v) } }.build()
        val said = try { http.newCall(Request.Builder().url(endpoints.openId).post(form).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty().take(4000) else "" } } catch (e: IOException) { throw SteamException("network", "Sem conexão com a Steam para confirmar o login.") }
        if (said.lines().none { it.trim() == "is_valid:true" }) throw SteamException("not_valid", "A Steam não reconheceu esta resposta de login.")
        return id
    }

    // ------------------------------------------------------------------------------------------------ dados
    private suspend fun get(path: String, params: Map<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val url = (endpoints.api + path).toHttpUrl().newBuilder().apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        try {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                when {
                    r.code == 401 || r.code == 403 -> throw SteamException("key_refused", "A Steam recusou a chave desta conta: ela foi revogada ou não é válida. Crie outra e atualize em Ajustes > Conexões > Steam.")
                    r.code == 429 -> throw SteamException("too_many", "A Steam pediu para esperar um pouco antes de sincronizar de novo.")
                    !r.isSuccessful -> throw SteamException("steam_error", "A Steam respondeu ${r.code}. Tente mais tarde.")
                }
                val body = r.body!!.byteStream().use { it.readNBytesCompat(MAX_BODY) }
                runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrElse { throw SteamException("steam_error", "A Steam mandou uma resposta que não dá para ler.") }
            }
        } catch (e: SteamException) { throw e } catch (_: IOException) { throw SteamException("network", "Sem conexão com a Steam. A biblioteca guardada continua disponível.") } // a mensagem original pode ter a chave no endereço
    }

    private suspend fun profile(id: String, key: String) {
        val p = get("/ISteamUser/GetPlayerSummaries/v2/", mapOf("key" to key, "steamids" to id)).optJSONObject("response")?.optJSONArray("players")?.optJSONObject(0)
        if (p != null) put(id) { it.put("name", p.optString("personaname").take(80)).put("avatar", p.optString("avatarfull")) }
    }

    /** Nome e foto do perfil público, sem chave. */
    private suspend fun publicProfile(id: String) = withContext(Dispatchers.IO) {
        val xml = http.newCall(Request.Builder().url(endpoints.openId.toHttpUrl().newBuilder().encodedPath("/profiles/$id/").addQueryParameter("xml", "1").build()).build()).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
        fun tag(n: String) = Regex("<$n>(?:<!\\[CDATA\\[)?(.*?)(?:]]>)?</$n>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim().orEmpty()
        if (tag("steamID64") == id) put(id) { it.put("name", tag("steamID").take(80)).put("avatar", tag("avatarFull")) }
    }

    class SyncResult(val games: Int, val details: Int, val pending: Int, val warning: String?)

    /**
     * Atualiza a lista da conta e depois as fichas que faltam, 50 por vez. Se a rede cair no meio, o que já veio fica e a próxima vez continua dali.
     */
    suspend fun sync(account: SteamAccount, progress: (String) -> Unit = {}): SyncResult {
        var count = 0
        if (account.hasKey) {
            progress("Lendo a lista de jogos…")
            val r = get("/IPlayerService/GetOwnedGames/v1/", mapOf("key" to key(account.id), "steamid" to account.id, "include_appinfo" to "1", "include_played_free_games" to "1", "format" to "json")).optJSONObject("response") ?: JSONObject()
            // resposta vazia não é "zero jogos": é um perfil com os jogos em privado. Nada do que estava guardado se perde.
            val list = r.optJSONArray("games") ?: if (r.has("game_count")) JSONArray() else throw SteamException("private", "A Steam não mostrou os jogos: em Editar perfil > Privacidade, deixe “Detalhes dos jogos” visível ou use a chave desta mesma conta.")
            count = store.saveOwned("steam:${account.id}", Shop.STEAM, (0 until list.length()).map { list.getJSONObject(it) }.map { GameStore.Owned(it.getLong("appid").toString(), it.optString("name"), it.optInt("playtime_forever"), it.optLong("rtime_last_played") * 1000) })
            put(account.id) { it.put("syncedAt", System.currentTimeMillis()) }
        }
        val (done, left, warning) = details("steam:${account.id}", progress)
        return SyncResult(count, done, left, warning)
    }

    /** Fichas públicas dos jogos sem capa ou com ficha antiga. */
    suspend fun details(account: String?, progress: (String) -> Unit = {}): Triple<Int, Int, String?> {
        val want = store.needInfo(account, System.currentTimeMillis() - INFO_AGE); var done = 0
        for (chunk in want.chunked(50)) {
            progress("Buscando capas e detalhes: $done de ${want.size}")
            val input = JSONObject().put("ids", JSONArray(chunk.map { JSONObject().put("appid", it.toLong()) })).put("context", JSONObject().put("language", "brazilian").put("country_code", "BR"))
                .put("data_request", JSONObject().put("include_assets", true).put("include_platforms", true).put("include_basic_info", false))
            val items = try { get("/IStoreBrowseService/GetItems/v1/", mapOf("input_json" to input.toString())).optJSONObject("response")?.optJSONArray("store_items") } catch (e: SteamException) { return Triple(done, want.size - done, e.message) }
            val found = HashMap<String, GameStore.Info>()
            if (items != null) for (i in 0 until items.length()) items.getJSONObject(i).let { o -> val id = o.optLong("id", o.optLong("appid")).toString(); found[id] = info(id, o) }
            store.saveInfo(chunk.map { found[it] ?: GameStore.Info("steam:$it", null, "", "", -1, 0, "", true) })
            done += chunk.size
        }
        return Triple(done, 0, null)
    }

    private fun info(id: String, o: JSONObject): GameStore.Info {
        val a = o.optJSONObject("assets"); val format = a?.optString("asset_url_format").orEmpty()
        fun art(vararg names: String): String = names.firstNotNullOfOrNull { n -> a?.optString(n)?.takeIf { it.isNotEmpty() && format.contains("\${FILENAME}") } }?.let { endpoints.images + format.replace("\${FILENAME}", it) }.orEmpty()
        val p = o.optJSONObject("platforms"); val pads = o.optJSONObject("categories")?.optJSONArray("controller_categoryids")?.let { c -> (0 until c.length()).map { c.getInt(it) } }.orEmpty()
        return GameStore.Info(
            "steam:$id", null, art("library_capsule", "header"), art("library_hero", "header"),
            when { 28 in pads -> 2; 18 in pads -> 1; a == null -> -1; else -> 0 }, p?.optInt("steam_deck_compat_category") ?: 0,
            listOfNotNull("windows".takeIf { p?.optBoolean("windows") == true }, "mac".takeIf { p?.optBoolean("mac") == true }, "linux".takeIf { p?.optBoolean("steamos_linux") == true }).joinToString(","),
            o.optInt("success", 1) != 1 || !o.optBoolean("visible", true),
        )
    }

    /** Descrição, estúdio, gêneros e conquistas, para a tela de um jogo só. Nada fica guardado. */
    suspend fun about(shopId: String, account: SteamAccount?): JSONObject {
        val input = JSONObject().put("ids", JSONArray().put(JSONObject().put("appid", shopId.toLong()))).put("context", JSONObject().put("language", "brazilian").put("country_code", "BR"))
            .put("data_request", JSONObject().put("include_basic_info", true).put("include_release", true).put("include_platforms", true))
        val o = get("/IStoreBrowseService/GetItems/v1/", mapOf("input_json" to input.toString())).optJSONObject("response")?.optJSONArray("store_items")?.optJSONObject(0) ?: JSONObject()
        val b = o.optJSONObject("basic_info"); fun names(k: String) = b?.optJSONArray(k)?.let { a -> (0 until a.length()).joinToString { a.getJSONObject(it).optString("name") } }.orEmpty()
        val out = JSONObject().put("about", b?.optString("short_description").orEmpty()).put("developers", names("developers")).put("publishers", names("publishers")).put("released", (o.optJSONObject("release")?.optLong("steam_release_date") ?: 0) * 1000)
        if (account?.hasKey == true) runCatching {
            val s = get("/ISteamUserStats/GetPlayerAchievements/v1/", mapOf("key" to key(account.id), "steamid" to account.id, "appid" to shopId)).optJSONObject("playerstats")?.optJSONArray("achievements")
            if (s != null && s.length() > 0) out.put("achievements", s.length()).put("achieved", (0 until s.length()).count { s.getJSONObject(it).optInt("achieved") == 1 })
        }
        return out
    }

    companion object {
        private const val MAX_BODY = 24 * 1024 * 1024
        private const val INFO_AGE = 30L * 24 * 3600_000
        const val KEY_PAGE = "https://steamcommunity.com/dev/apikey"
        /** O AppID de um endereço da loja ("store.steampowered.com/app/620/...") ou de um número. */
        fun appId(s: String): String? = Regex("(?:/app/|^\\s*)([0-9]{1,10})(?:\\D|$)").find(s)?.groupValues?.get(1)
        private const val PAGE = "<!doctype html><html lang=pt-BR><meta charset=utf-8><meta name=viewport content='width=device-width'><title>{t}</title><style>body{font:18px/1.5 system-ui;background:#0b0d12;color:#e8eaf2;display:grid;place-content:center;min-height:100vh;margin:0;padding:24px;text-align:center}a{color:#0b0d12;background:#a99bff;padding:14px 22px;border-radius:14px;text-decoration:none;font-weight:600}</style><h1>{t}</h1><p>{x}</p><p><a href='intent:#Intent;action=android.intent.action.MAIN;category=android.intent.category.LAUNCHER;package={p};end'>Voltar ao Quil</a></p></html>"
    }
}

internal fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val b = ByteArray(32 * 1024)
    while (true) { val n = read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > max) throw IOException("resposta grande demais") }
    return out.toByteArray()
}
