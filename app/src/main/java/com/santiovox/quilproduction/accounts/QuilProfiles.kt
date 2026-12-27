package com.santiovox.quilproduction.accounts

import android.app.KeyguardManager
import android.content.Context
import android.util.Base64
import com.santiovox.quilproduction.runtime.AppKeys
import com.santiovox.quilproduction.runtime.AuthModule
import com.santiovox.quilproduction.runtime.BridgeContext
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.BridgeMethod
import com.santiovox.quilproduction.runtime.StreamHub
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.util.WeakHashMap
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** O que a tela de entrada mostra; [answer] é completada uma vez (null = cancelou). */
class LoginRequest(val appName: String, val profiles: List<QuilProfiles.Profile>, val selected: String?, val error: String?, val deviceLock: Boolean, val onlyUnlock: Boolean, val answer: CompletableDeferred<LoginAnswer?> = CompletableDeferred())

class NewProfile(val name: String, val emoji: String, val lock: String, val pin: String)

class LoginAnswer(val profileId: String?, val create: NewProfile?, val pin: String, val keep: Boolean)

/**
 * Perfis do Quil e `Quil.login` (V5 M-12): entrar num app sem sair do Quil, sem servidor e sem cadastro em nenhuma empresa. O perfil fica no aparelho; cada
 * app recebe só o nome, a figura e um id próprio (HMAC do segredo do perfil com o id do app), então dois apps não conseguem cruzar o mesmo usuário.
 *
 * O bloqueio do perfil (digital/PIN do aparelho ou PIN próprio) decide quem entra; ele não cifra os dados que o app guardar.
 * Quem tem servidor confere o token: ES256 com chave do Android Keystore, uma por app e perfil, que não sai do aparelho nem vai no backup.
 */
object QuilProfiles {
    private const val PREFS = "quil_perfis"
    private const val MAX_PROFILES = 20
    private const val ROUNDS = 120_000
    private const val FREE_TRIES = 5
    val LOCKS = listOf("none", "device", "pin")

    class Profile(val id: String, val name: String, val emoji: String, val lock: String, val createdAt: Long, internal val json: JSONObject)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
    internal fun b64url(b: ByteArray): String = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    private fun unb64(s: String): ByteArray = Base64.decode(s, Base64.URL_SAFE)

    private fun of(o: JSONObject) = Profile(o.getString("id"), o.getString("name"), o.optString("emoji", "🙂"), o.optString("lock", "none"), o.optLong("createdAt"), o)

    @Synchronized
    fun list(c: Context): List<Profile> = runCatching { JSONArray(prefs(c).getString("perfis", "[]")).let { a -> List(a.length()) { of(a.getJSONObject(it)) } } }.getOrDefault(emptyList())

    @Synchronized
    private fun save(c: Context, l: List<JSONObject>) { prefs(c).edit().putString("perfis", JSONArray(l).toString()).commit() }

    private fun cleanName(s: String): String = s.filter { it.code >= 32 && it.code != 127 }.trim().take(40).ifEmpty { throw BridgeException("bad_args", "Escreva um nome para o perfil") }

    private fun hash(pin: String, salt: ByteArray, rounds: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, rounds, 256)).encoded

    private fun applyLock(o: JSONObject, lock: String, pin: String): JSONObject {
        if (lock !in LOCKS) throw BridgeException("bad_args", "Bloqueio desconhecido")
        listOf("salt", "hash", "rounds", "wrong", "until").forEach { o.remove(it) }
        if (lock == "pin") {
            if (!Regex("[0-9]{4,12}").matches(pin)) throw BridgeException("bad_args", "O PIN precisa ter de 4 a 12 números")
            val salt = random(16)
            o.put("salt", b64url(salt)).put("rounds", ROUNDS).put("hash", b64url(hash(pin, salt, ROUNDS)))
        }
        return o.put("lock", lock)
    }

    fun create(c: Context, n: NewProfile): Profile {
        val o = JSONObject().put("id", b64url(random(9))).put("name", cleanName(n.name)).put("emoji", n.emoji.take(8).ifBlank { "🙂" }).put("secret", b64url(random(32))).put("createdAt", System.currentTimeMillis())
        applyLock(o, n.lock, n.pin)
        synchronized(this) {
            val all = list(c)
            if (all.size >= MAX_PROFILES) throw BridgeException("limit_reached", "Máximo de $MAX_PROFILES perfis")
            save(c, all.map { it.json } + o)
        }
        return of(o)
    }

    /** Nome, figura e, se [lock] vier, o bloqueio. Quem chama já conferiu o bloqueio atual. */
    @Synchronized
    fun update(c: Context, id: String, name: String, emoji: String, lock: String? = null, pin: String = "") {
        save(c, list(c).map { p -> if (p.id != id) p.json else p.json.put("name", cleanName(name)).put("emoji", emoji.take(8).ifBlank { "🙂" }).also { if (lock != null) applyLock(it, lock, pin) } })
        generation++
    }

    @Synchronized
    fun remove(c: Context, id: String) {
        list(c).firstOrNull { it.id == id }?.let { p -> com.santiovox.quilproduction.runtime.Continuity.forgetPerson(c) { app -> userId(p, app) } }
        for (app in appsOf(c, id)) { prefs(c).edit().remove("s:$app").commit(); runCatching { AppKeys.delete(keyAlias(app, id)) } }
        open.values.removeAll { it == id }
        save(c, list(c).filter { it.id != id }.map { it.json })
        generation++
    }

    /** Confere o PIN. Depois de cinco erros, a espera dobra a cada novo erro (30 s até 1 h), e continua valendo se o Quil for fechado. */
    @Synchronized
    fun checkPin(c: Context, id: String, pin: String, now: Long = System.currentTimeMillis()): Boolean {
        val all = list(c).map { it.json }
        val o = all.firstOrNull { it.getString("id") == id } ?: return false
        if (o.optString("lock") != "pin") return true
        val left = o.optLong("until") - now
        if (left > 0) throw BridgeException("too_many_attempts", "Muitas tentativas: espere ${(left + 999) / 1000} s")
        val ok = MessageDigest.isEqual(unb64(o.getString("hash")), hash(pin, unb64(o.getString("salt")), o.getInt("rounds")))
        if (ok) { o.remove("wrong"); o.remove("until") } else {
            val wrong = o.optInt("wrong") + 1
            o.put("wrong", wrong)
            if (wrong >= FREE_TRIES) o.put("until", now + minOf(3_600_000L, 30_000L shl minOf(wrong - FREE_TRIES, 7)))
        }
        save(c, all)
        return ok
    }

    // ------------------------------------------------------------------ sessões

    /** Entrou sem "manter conectado": vale enquanto a página estiver aberta. */
    private val open = WeakHashMap<StreamHub, String>()

    /** Muda quando um perfil é alterado ou apagado (as telas releem). */
    @Volatile var generation = 0
        private set

    /** Apps em que o perfil está conectado. */
    fun appsOf(c: Context, profileId: String): List<String> = prefs(c).all.filter { it.key.startsWith("s:") && it.value == profileId }.map { it.key.substring(2) }

    fun signOut(c: Context, appId: String) { prefs(c).edit().remove("s:$appId").commit(); generation++ }

    @Synchronized
    private fun current(ctx: BridgeContext): Profile? {
        val c = ctx.services.context
        val id = open[ctx.streams] ?: prefs(c).getString("s:${ctx.app.id}", null) ?: return null
        return list(c).firstOrNull { it.id == id }
    }

    /** Quem está usando este app agora (o id que o app conhece), ou null se ninguém entrou. */
    fun currentId(ctx: BridgeContext): String? = current(ctx)?.let { userId(it, ctx.app.id) }

    @Synchronized
    fun forgetApp(c: Context, appId: String) { // as chaves saem com as outras do app (AppKeys.deleteAll)
        signOut(c, appId)
        val all = list(c).map { it.json }
        if (all.any { it.optJSONObject("as")?.has(appId) == true }) save(c, all.onEach { it.optJSONObject("as")?.remove(appId) })
    }

    /** O id desta pessoa no app: próprio de cada aparelho e app, a não ser que ela tenha dito que é a mesma de um app que veio de outro ([claim]). */
    fun userId(p: Profile, appId: String): String = p.json.optJSONObject("as")?.optString(appId)?.takeIf { it.isNotEmpty() } ?: ownId(p, appId)

    /**
     * O app chegou com o trabalho de alguém de outro aparelho. O id de lá está nos dados do app (chaves, bancos): se é a mesma pessoa, este perfil passa a
     * usá-lo aqui, e tudo o que era dela continua dela. Só com um sim na tela do Quil.
     */
    private suspend fun claim(ctx: BridgeContext, p: Profile) {
        val c = ctx.services.context; val app = ctx.app.id
        if (p.json.optJSONObject("as")?.has(app) == true) return
        val there = withContext(Dispatchers.IO) { com.santiovox.quilproduction.runtime.Continuity.people(c, app) }
        if (ownId(p, app) in there) return
        val taken = list(c).map { userId(it, app) }
        val free = there.filterKeys { it !in taken }.entries
        val (id, name) = free.firstOrNull { it.value.equals(p.name, ignoreCase = true) } ?: free.singleOrNull() ?: return
        val shown = name.filterNot { it.isISOControl() }.take(40)
        if (!ctx.services.host.confirm("É você?", "«${ctx.app.name}» veio de outro aparelho com o trabalho de «$shown». Se for seu, ele continua no perfil «${p.name}».", "É meu")) return
        synchronized(this) { save(c, list(c).map { q -> q.json.also { if (q.id == p.id) it.put("as", (it.optJSONObject("as") ?: JSONObject()).put(app, id)) } }) }
        ctx.audit("login", "o perfil assumiu o trabalho que veio de outro aparelho")
    }

    private fun ownId(p: Profile, appId: String): String =
        b64url(Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(unb64(p.json.getString("secret")), "HmacSHA256")) }.doFinal("quil-login:$appId".toByteArray())).take(24)

    private fun user(p: Profile, appId: String) = JSONObject().put("id", userId(p, appId)).put("name", p.name).put("emoji", p.emoji).put("locked", p.lock != "none")

    // ------------------------------------------------------------------ token

    private fun keyAlias(appId: String, profileId: String) = "${AppKeys.prefix(appId)}login.$profileId"

    private fun fixed(n: BigInteger): ByteArray = n.toByteArray().let { b -> if (b.size > 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b }

    /** Assinatura DER (SEQUENCE de dois INTEGER) para o formato do JWT (r e s com 32 bytes cada). */
    internal fun derToRaw(der: ByteArray): ByteArray {
        var at = if (der[1].toInt() and 0x80 != 0) 2 + (der[1].toInt() and 0x7f) else 2
        fun next(): ByteArray { require(der[at].toInt() == 2); val n = der[at + 1].toInt(); val v = der.copyOfRange(at + 2, at + 2 + n); at += 2 + n; return fixed(BigInteger(1, v)) }
        return next() + next()
    }

    private fun token(p: Profile, appId: String, nonce: String, audience: String, ttlSeconds: Long, verified: Boolean): JSONObject {
        val alias = keyAlias(appId, p.id)
        if (!AppKeys.exists(alias)) AppKeys.create(alias, "ec", false)
        val store = AppKeys.store()
        val point = (store.getCertificate(alias).publicKey as ECPublicKey).w
        val jwk = JSONObject().put("kty", "EC").put("crv", "P-256").put("x", b64url(fixed(point.affineX))).put("y", b64url(fixed(point.affineY)))
        // impressão digital da chave (RFC 7638): o servidor guarda no primeiro acesso e exige a mesma depois
        val kid = b64url(MessageDigest.getInstance("SHA-256").digest("""{"crv":"P-256","kty":"EC","x":"${jwk.getString("x")}","y":"${jwk.getString("y")}"}""".toByteArray()))
        val now = System.currentTimeMillis() / 1000
        val claims = JSONObject().put("iss", "quil").put("aud", audience.ifEmpty { appId }).put("app", appId).put("sub", userId(p, appId)).put("name", p.name).put("iat", now).put("exp", now + ttlSeconds)
            .put("jti", b64url(random(12))).put("amr", JSONArray(if (verified) listOf(if (p.lock == "pin") "pin" else "user") else emptyList<String>()))
        if (nonce.isNotEmpty()) claims.put("nonce", nonce)
        val head = JSONObject().put("alg", "ES256").put("typ", "JWT").put("kid", kid).put("jwk", jwk)
        val body = b64url(head.toString().toByteArray()) + "." + b64url(claims.toString().toByteArray())
        val sig = Signature.getInstance("SHA256withECDSA").apply { initSign(store.getKey(alias, null) as PrivateKey); update(body.toByteArray()) }.sign()
        return JSONObject().put("token", body + "." + b64url(derToRaw(sig))).put("publicKey", jwk).put("keyId", kid).put("expiresAt", (now + ttlSeconds) * 1000)
    }

    // ------------------------------------------------------------------ ponte

    fun deviceSecure(c: Context) = c.getSystemService(KeyguardManager::class.java).isDeviceSecure

    /** Mostra a entrada até dar certo ou o usuário cancelar. [fixed] = só confirmar este perfil (reautenticação). */
    private suspend fun ask(ctx: BridgeContext, fixed: Profile?): Pair<Profile, Boolean> {
        val c = ctx.services.context
        var selected = fixed?.id ?: current(ctx)?.id
        var error: String? = null
        while (true) {
            val a = ctx.services.host.login(LoginRequest(ctx.app.name, if (fixed != null) listOf(fixed) else list(c), selected, error, deviceSecure(c), fixed != null)) ?: throw BridgeException("cancelled", "O usuário não entrou")
            try {
                if (a.create != null && fixed == null) {
                    if (a.create.lock == "device" && !AuthModule.ask(ctx.services.host, "Proteger o perfil", "«${cleanName(a.create.name)}»")) { error = "A confirmação do aparelho foi cancelada"; continue }
                    return withContext(Dispatchers.Default) { create(c, a.create) } to a.keep
                }
                val p = list(c).firstOrNull { it.id == a.profileId } ?: throw BridgeException("not_found", "Escolha um perfil")
                selected = p.id
                val ok = when (p.lock) {
                    "pin" -> withContext(Dispatchers.Default) { checkPin(c, p.id, a.pin) }
                    "device" -> AuthModule.ask(ctx.services.host, "Entrar como ${p.name}", "«${ctx.app.name}»")
                    else -> true
                }
                if (ok) return p to a.keep
                error = if (p.lock == "pin") "PIN incorreto" else "A confirmação do aparelho foi cancelada"
            } catch (e: BridgeException) {
                error = e.message
            }
        }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        fun params(p: JSONObject) = Triple(p.optString("nonce", "").take(200), p.optString("audience", "").take(200), p.optLong("ttl", 3600).coerceIn(60, 30 * 86_400))

        m["login.open"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context
            val (nonce, audience, ttl) = params(p)
            val now = if (p.optBoolean("switchUser")) null else current(ctx)
            val (picked, keep) = if (now != null) now to null else ask(ctx, null).let { it.first to it.second }
            if (keep != null) {
                claim(ctx, picked)
                synchronized(this) {
                    open[ctx.streams] = picked.id
                    prefs(c).edit().apply { if (keep) putString("s:${ctx.app.id}", picked.id) else remove("s:${ctx.app.id}") }.commit()
                }
                ctx.audit("login", "entrou com um perfil do Quil")
            }
            val profile = list(c).firstOrNull { it.id == picked.id } ?: picked // com o id que ele acabou de assumir
            withContext(Dispatchers.IO) { runCatching { com.santiovox.quilproduction.runtime.Continuity.person(c, ctx.app.id, userId(profile, ctx.app.id), profile.name) } }
            withContext(Dispatchers.IO) { token(profile, ctx.app.id, nonce, audience, ttl, keep != null && profile.lock != "none") }.put("user", user(profile, ctx.app.id)).put("fresh", keep != null)
        }

        m["login.current"] = BridgeMethod { ctx, _ -> JSONObject().put("user", current(ctx)?.let { user(it, ctx.app.id) } ?: JSONObject.NULL) }

        m["login.token"] = BridgeMethod { ctx, p ->
            val profile = current(ctx) ?: throw BridgeException("not_signed_in", "Ninguém entrou neste app: chame Quil.login()")
            val (nonce, audience, ttl) = params(p)
            withContext(Dispatchers.IO) { token(profile, ctx.app.id, nonce, audience, ttl, false) }
        }

        // Confirma de novo quem está usando (antes de mostrar ou apagar algo importante).
        m["login.verify"] = BridgeMethod { ctx, p ->
            val profile = current(ctx) ?: throw BridgeException("not_signed_in", "Ninguém entrou neste app: chame Quil.login()")
            val (nonce, audience, ttl) = params(p)
            if (profile.lock == "none") throw BridgeException("no_lock", "O perfil não tem bloqueio: o usuário pode pôr um em Ajustes → Perfis do Quil")
            ask(ctx, profile)
            withContext(Dispatchers.IO) { token(profile, ctx.app.id, nonce, audience, ttl, true) }
        }

        m["login.logout"] = BridgeMethod { ctx, _ ->
            synchronized(this) { open.remove(ctx.streams) }
            signOut(ctx.services.context, ctx.app.id)
            JSONObject()
        }
    }
}
