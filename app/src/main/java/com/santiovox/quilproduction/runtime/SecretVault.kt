package com.santiovox.quilproduction.runtime

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** De onde vêm as chaves do cofre (no aparelho, o Android Keystore). */
interface VaultKeys {
    /** A chave do alias, criada se ainda não existir. [auth] = só usável logo depois de autenticar o usuário. */
    fun obtain(alias: String, auth: Boolean = false): SecretKey
    fun delete(alias: String)
}

object KeystoreVaultKeys : VaultKeys {
    override fun obtain(alias: String, auth: Boolean): SecretKey {
        if (!AppKeys.exists(alias)) {
            try {
                AppKeys.create(alias, "aes", auth = auth)
            } catch (e: Exception) {
                if (auth) throw BridgeException("auth_unavailable", "Defina um bloqueio de tela no Android para usar segredos com autenticação")
                throw e
            }
        }
        return AppKeys.store().getKey(alias, null) as SecretKey
    }

    override fun delete(alias: String) = AppKeys.delete(alias)
}

/**
 * Restrições de um segredo. [hosts] limita para onde ele pode ser ENVIADO (cabeçalho com `{{secret:nome}}`), sem o
 * JavaScript precisar lê-lo; [exportable] false impede `secrets.get`; [auth] exige autenticação recente;
 * [expiresAt] apaga depois do prazo.
 */
class SecretPolicy(
    val hosts: List<String> = emptyList(),
    val exportable: Boolean = true,
    val auth: Boolean = false,
    val expiresAt: Long = 0,
) {
    val isDefault get() = hosts.isEmpty() && exportable && !auth && expiresAt == 0L

    fun allowsHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return hosts.any { p ->
            if (p.startsWith("*.")) h.endsWith(p.substring(1)) && h.length > p.length - 1 else h == p
        }
    }

    /** Forma canônica: entra como dado autenticado, então alterar a regra no arquivo quebra a decifração. */
    fun canonical(): String = "h=${hosts.joinToString(",")};x=$exportable;a=$auth;e=$expiresAt"

    fun toJson(): JSONObject = JSONObject().put("hosts", JSONArray(hosts)).put("exportable", exportable).put("auth", auth).put("expiresAt", expiresAt)

    companion object {
        private val HOST = Regex("(\\*\\.)?[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*|\\[[0-9a-f:]+\\]")

        fun fromJson(o: JSONObject): SecretPolicy {
            val hosts = o.optJSONArray("hosts")?.let { a -> (0 until a.length()).map { a.optString(it).lowercase() } }.orEmpty()
            return SecretPolicy(hosts, o.optBoolean("exportable", true), o.optBoolean("auth", false), o.optLong("expiresAt", 0))
        }

        /** Valida o que o app pediu. Segredo preso a destinos não é exportável a menos que o app peça. */
        fun parse(params: JSONObject, now: Long): SecretPolicy {
            val hosts = params.optJSONArray("hosts")?.let { a -> (0 until a.length()).map { a.optString(it).trim().lowercase() } }.orEmpty()
            if (hosts.size > 16 || hosts.any { it.length > 253 || !HOST.matches(it) || it == "*" }) {
                throw BridgeException("bad_args", "hosts: até 16 nomes como \"api.exemplo.com\" ou \"*.exemplo.com\"")
            }
            val exportable = if (params.has("exportable")) params.optBoolean("exportable") else hosts.isEmpty()
            val expires = params.optLong("expiresAt", 0)
            if (expires != 0L && expires <= now) throw BridgeException("bad_args", "expiresAt precisa estar no futuro (ms)")
            return SecretPolicy(hosts, exportable, params.optBoolean("auth", false), expires)
        }
    }
}

/**
 * Cofre de segredos por app (tokens de API, senhas de servidores): valores cifrados com uma chave AES do Android
 * Keystore exclusiva do app, gravados em `apps/<id>/secrets.json` (fora do alcance do `Quil.fs`). O nome e as regras de
 * cada segredo entram como dado autenticado. Nunca vai para o registro de atividade.
 *
 * O arquivo guarda o alias da chave em uso: [rotate] só apaga a chave antiga DEPOIS de gravar o cofre recifrado, então
 * um processo morto no meio deixa o cofre legível com uma das duas chaves.
 */
class SecretVault(
    private val file: File,
    private val keyAlias: String,
    private val keys: VaultKeys = KeystoreVaultKeys,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val authAlias = "$keyAlias.auth"

    private fun alias(o: JSONObject): String = o.optString("alias", "").ifEmpty { keyAlias }

    private fun load(): JSONObject = if (file.isFile) {
        runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrElse { throw BridgeException("vault_corrupted", "O cofre do app está ilegível") }
    } else JSONObject().put("v", 1).put("items", JSONObject())

    private fun save(o: JSONObject) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(o.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }

    private fun policyOf(item: JSONObject): SecretPolicy = item.optJSONObject("policy")?.let { SecretPolicy.fromJson(it) } ?: SecretPolicy()

    private fun aad(name: String, policy: SecretPolicy): ByteArray =
        (if (policy.isDefault) name else "$name|${policy.canonical()}").toByteArray()

    private fun seal(key: SecretKey, name: String, value: ByteArray, policy: SecretPolicy): JSONObject {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key); updateAAD(aad(name, policy)) }
        val ct = c.whole(value)
        val b64 = Base64.getEncoder()
        val item = JSONObject().put("iv", b64.encodeToString(c.iv)).put("ct", b64.encodeToString(ct)).put("t", now())
        if (!policy.isDefault) item.put("policy", policy.toJson())
        return item
    }

    private fun open(key: SecretKey, name: String, item: JSONObject): ByteArray {
        val b64 = Base64.getDecoder()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, b64.decode(item.getString("iv"))))
        c.updateAAD(aad(name, policyOf(item)))
        return c.whole(b64.decode(item.getString("ct")))
    }

    private fun keyFor(o: JSONObject, policy: SecretPolicy): SecretKey =
        if (policy.auth) keys.obtain(authAlias, auth = true) else keys.obtain(alias(o))

    /** Item válido (apaga e recusa o vencido). */
    private fun item(o: JSONObject, name: String): JSONObject? {
        val items = o.getJSONObject("items")
        val item = items.optJSONObject(name) ?: return null
        val expires = policyOf(item).expiresAt
        if (expires != 0L && expires <= now()) {
            items.remove(name)
            save(o)
            throw BridgeException("secret_expired", "O segredo venceu e foi apagado")
        }
        return item
    }

    private fun decrypt(o: JSONObject, name: String, item: JSONObject): String = try {
        String(open(keyFor(o, policyOf(item)), name, item), Charsets.UTF_8)
    } catch (e: android.security.keystore.UserNotAuthenticatedException) {
        throw BridgeException("auth_required", "Chame Quil.auth.confirm() e use o segredo em até 30 s")
    } catch (e: GeneralSecurityException) {
        throw BridgeException("vault_corrupted", "Não foi possível decifrar este segredo (chave perdida ou arquivo alterado)")
    }

    @Synchronized
    fun set(name: String, value: String, policy: SecretPolicy = SecretPolicy()) {
        val o = load()
        val items = o.getJSONObject("items")
        if (!items.has(name) && items.length() >= MAX_ITEMS) throw BridgeException("limit_reached", "Máximo de $MAX_ITEMS segredos")
        val sealed = try {
            seal(keyFor(o, policy), name, value.toByteArray(Charsets.UTF_8), policy)
        } catch (e: android.security.keystore.UserNotAuthenticatedException) {
            throw BridgeException("auth_required", "Chame Quil.auth.confirm() e grave em até 30 s")
        }
        items.put(name, sealed)
        save(o)
    }

    /** Leitura pelo JavaScript (recusa os não exportáveis). */
    @Synchronized
    fun get(name: String): String? {
        val o = load()
        val item = item(o, name) ?: return null
        if (!policyOf(item).exportable) {
            throw BridgeException("secret_not_exportable", "Este segredo só pode ser usado em cabeçalhos para os destinos permitidos")
        }
        return decrypt(o, name, item)
    }

    /** Uso pelo Quil num pedido para [host]: só se as regras do segredo permitirem esse destino. */
    @Synchronized
    fun useFor(name: String, host: String): String {
        val o = load()
        val item = item(o, name) ?: throw BridgeException("not_found", "Segredo não encontrado: ${name.take(60)}")
        val policy = policyOf(item)
        if (policy.hosts.isNotEmpty() && !policy.allowsHost(host)) {
            throw BridgeException("secret_host_denied", "O segredo '${name.take(60)}' não pode ser enviado para ${host.take(100)}")
        }
        return decrypt(o, name, item)
    }

    /** Regras de um segredo, sem o valor. */
    @Synchronized
    fun info(name: String): JSONObject? {
        val o = load()
        val item = item(o, name) ?: return null
        return policyOf(item).toJson().put("updatedAt", item.optLong("t"))
    }

    @Synchronized
    fun delete(name: String): Boolean {
        val o = load()
        val removed = o.getJSONObject("items").remove(name) != null
        if (removed) save(o)
        return removed
    }

    @Synchronized
    fun keys(): List<String> = load().getJSONObject("items").keys().asSequence().toList().sorted()

    /**
     * V5 §49 — só para o backup CIFRADO POR SENHA: os valores decifrados com as regras de cada um. Os que exigem
     * autenticação (digital/PIN) ficam de fora (decifrá-los exigiria o usuário agora) e voltam na lista [Pair.second].
     */
    @Synchronized
    internal fun exportForBackup(): Pair<JSONObject, List<String>> {
        val o = load()
        val items = o.getJSONObject("items")
        val out = JSONObject()
        val skipped = mutableListOf<String>()
        for (name in items.keys().asSequence().toList()) {
            val item = items.getJSONObject(name)
            val policy = policyOf(item)
            if (policy.auth) { skipped += name; continue }
            val plain = runCatching { open(keyFor(o, policy), name, item) }.getOrNull()
            if (plain == null) { skipped += name; continue }
            out.put(name, JSONObject().put("v", String(plain, Charsets.UTF_8)).put("policy", policy.toJson()))
            plain.fill(0)
        }
        return out to skipped
    }

    /** Restauração: grava os valores neste cofre, cifrados com a chave do Android Keystore DESTE aparelho. */
    @Synchronized
    internal fun importFromBackup(values: JSONObject) {
        for (name in values.keys().asSequence().toList()) {
            val e = values.getJSONObject(name)
            set(name, e.getString("v"), SecretPolicy.fromJson(e.getJSONObject("policy")))
        }
    }

    @Synchronized
    fun clear() {
        val current = runCatching { alias(load()) }.getOrDefault(keyAlias)
        file.delete()
        keys.delete(current)
        if (current != keyAlias) keys.delete(keyAlias)
        keys.delete(authAlias)
    }

    /**
     * Gera uma chave nova, cifra tudo de novo, grava e só então apaga a chave antiga. Segredos com autenticação ficam na
     * chave própria deles (decifrá-los exigiria o usuário) e não entram na contagem.
     */
    @Synchronized
    fun rotate(): Int {
        val o = load()
        val items = o.getJSONObject("items")
        val oldAlias = alias(o)
        val oldKey = keys.obtain(oldAlias)
        // Mantém o prefixo do app: AppKeys.deleteAll também apaga as chaves novas.
        var newAlias = "$keyAlias.r${now()}"
        if (newAlias == oldAlias) newAlias += "b"
        val sealed = JSONObject()
        var count = 0
        var done = false
        try {
            val newKey = keys.obtain(newAlias)
            for (name in items.keys().asSequence().toList()) {
                val item = items.getJSONObject(name)
                val policy = policyOf(item)
                if (policy.auth) {
                    sealed.put(name, item)
                    continue
                }
                val plain = open(oldKey, name, item)
                sealed.put(name, seal(newKey, name, plain, policy))
                plain.fill(0)
                count++
            }
            save(JSONObject().put("v", 1).put("alias", newAlias).put("items", sealed))
            done = true
        } finally {
            if (!done) keys.delete(newAlias)
        }
        keys.delete(oldAlias)
        return count
    }

    companion object {
        const val MAX_ITEMS = 500
        const val MAX_VALUE_CHARS = 64 * 1024
        private val vaults = java.util.concurrent.ConcurrentHashMap<String, SecretVault>()
        fun of(context: BridgeContext): SecretVault = of(context.app.id, context.services.repo.appDir(context.app.id))
        fun of(appId: String, appDir: File): SecretVault = vaults.getOrPut(appId) {
            SecretVault(File(appDir, "secrets.json"), AppKeys.secretsAlias(appId))
        }

        /** Apaga o cofre em memória de um app removido. */
        fun forget(appId: String) {
            vaults.remove(appId)
        }
    }
}

/** Troca `{{secret:nome}}` nos cabeçalhos de um pedido pelo valor, conferindo o destino. */
object SecretInjector {
    private val PLACEHOLDER = Regex("\\{\\{secret:([^{}]{1,128})\\}\\}")

    /** Cabeçalhos que usam segredos (para não seguirem redirecionamentos para outra origem). */
    fun namesIn(headers: Map<String, String>): Set<String> = headers.filterValues { PLACEHOLDER.containsMatchIn(it) }.keys

    /**
     * Segredo só viaja cifrado: `https`/`wss`, ou texto puro apenas para o próprio aparelho. [use] busca o valor e
     * recusa destinos não permitidos.
     */
    fun expand(headers: Map<String, String>, host: String, secure: Boolean, use: (String, String) -> String): Map<String, String> {
        val marked = namesIn(headers)
        if (marked.isEmpty()) return headers
        if (!secure && !NetAccess.isLoopbackHost(host)) {
            throw BridgeException("secret_host_denied", "Segredos só vão por https/wss (ou para o próprio aparelho)")
        }
        return headers.mapValues { (name, value) ->
            if (name !in marked) value
            else PLACEHOLDER.replace(value) { m -> use(m.groupValues[1], host) }
        }
    }
}
