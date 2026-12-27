package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.permissions.QuilPermission
import org.json.JSONObject
import java.io.Closeable
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Tudo o que fica "aberto" entre o app e o Android e manda eventos de volta: WebSockets, sockets, servidores,
 * sensores, downloads, Bluetooth, USB, shell, TTS... Cada stream tem um id aleatório; o JavaScript recebe eventos
 * `{ev, sid, d}` e fecha com `stream.close`. Ao fechar o app (ou recarregar a página) TUDO é fechado.
 *
 * Cada stream guarda as permissões que o autorizaram: se o usuário revogar QUALQUER uma delas com o app aberto, o canal
 * é fechado na hora (evento `stream.revoked`), em vez de continuar funcionando até o app ser fechado.
 */
/** Canal que escuta uma porta deste aparelho (servidor do app). O túnel público só publica portas do próprio app. */
interface LocalPortOwner {
    val localPort: Int
}

class StreamHub(
    private val sink: (JSONObject) -> Unit,
    private val max: Int = 64,
    /** Entrega um evento com bytes sem base64; false = este quadro da página não troca ArrayBuffer. */
    private val binarySink: ((event: JSONObject, bytes: ByteArray, joins: Boolean) -> Boolean)? = null,
) {
    /** Este app (esta página) tem um servidor aberto nesta porta? */
    fun ownsLocalPort(port: Int): Boolean = ArrayList(streams.values).any { (it.closeable as? LocalPortOwner)?.localPort == port }

    private class Entry(val closeable: Closeable, val permissions: Set<QuilPermission>)

    private val streams = ConcurrentHashMap<String, Entry>()
    private val random = SecureRandom()

    fun newId(prefix: String): String {
        val b = ByteArray(6)
        random.nextBytes(b)
        return prefix + "_" + b.joinToString("") { "%02x".format(it) }
    }

    /** Registra [c] sob [id]. Falha (IllegalStateException) se já há streams demais. */
    @Synchronized
    fun register(id: String, c: Closeable, permission: QuilPermission? = null, vararg also: QuilPermission) {
        check(streams.size < max) { "Canais abertos demais (máx. $max)" }
        streams[id] = Entry(c, setOfNotNull(permission) + also)
    }

    /** [register] que fecha [c] se não couber e devolve o erro pronto para o JavaScript. */
    fun registerOrClose(id: String, c: Closeable, permission: QuilPermission? = null, vararg also: QuilPermission) {
        try {
            register(id, c, permission, *also)
        } catch (e: IllegalStateException) {
            runCatching { c.close() }
            throw BridgeException("limit_reached", e.message ?: "limite")
        }
    }

    fun has(id: String) = streams.containsKey(id)
    fun count() = streams.size

    /** Quantos canais abertos têm um id com este prefixo ("db", "ws", "srv"...). */
    fun countPrefix(prefix: String) = streams.keys.count { it.startsWith(prefix + "_") }

    fun get(id: String): Closeable? = streams[id]?.closeable

    /** Id do primeiro canal aberto com este prefixo, se houver. */
    fun findPrefix(prefix: String): String? = streams.keys.firstOrNull { it.startsWith(prefix + "_") }
    fun permissionsOf(id: String): Set<QuilPermission> = streams[id]?.permissions.orEmpty()

    fun emit(sid: String, type: String, data: JSONObject = JSONObject()) {
        sink(JSONObject().put("ev", type).put("sid", sid).put("d", data))
    }

    /**
     * [emit] com bytes no campo `b64` do evento. Pedaços grandes vão num quadro binário (a tela de um programa do Windows passa de 30 MB por segundo,
     * e em base64 dentro de JSON não passava de 11); os pequenos, e todos onde o WebView não troca ArrayBuffer, seguem em base64. O SDK aceita os dois.
     * [joins]: é uma corrente de bytes, então pedaços seguidos que esperam a vez podem chegar juntos (uma mensagem de WebSocket não pode).
     */
    fun emitBytes(sid: String, type: String, data: JSONObject, bytes: ByteArray, count: Int = bytes.size, joins: Boolean = true) {
        val event = JSONObject().put("ev", type).put("sid", sid).put("d", data)
        if (count >= BINARY_FROM && binarySink != null) {
            data.put("b64", JSONObject().put(BinaryFrame.REF, 0))
            if (binarySink.invoke(event, bytes.copyOf(count), joins)) return
        }
        data.put("b64", java.util.Base64.getEncoder().encodeToString(if (count == bytes.size) bytes else bytes.copyOf(count)))
        sink(event)
    }

    companion object { const val BINARY_FROM = 1024 }

    /** Fecha e esquece. Devolve true se existia. */
    fun close(id: String): Boolean {
        val e = streams.remove(id) ?: return false
        runCatching { e.closeable.close() }
        return true
    }

    /** Fecha todos os canais que dependem de [p] e avisa o app. Devolve quantos. */
    fun closeByPermission(p: QuilPermission): Int {
        val ids = ArrayList(streams.entries).filter { p in it.value.permissions }.map { it.key }
        for (id in ids) {
            emit(id, "stream.revoked", JSONObject().put("permission", p.id))
            close(id)
        }
        return ids.size
    }

    fun closeAll() {
        // ArrayList(...) e não toList(): numa coleção concorrente o toList() do Kotlin pode lançar NoSuchElementException.
        ArrayList(streams.keys).forEach { close(it) }
    }
}
