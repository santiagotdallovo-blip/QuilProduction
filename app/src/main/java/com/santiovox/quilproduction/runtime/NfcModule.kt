package com.santiovox.quilproduction.runtime

import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.Locale

private class ReaderStream(private val stop: () -> Unit) : Closeable {
    override fun close() {
        Handler(Looper.getMainLooper()).post { runCatching(stop) }
    }
}

/** `Quil.nfc`: ler e gravar etiquetas NDEF enquanto o app está na tela (modo leitor). Sem emulação de cartão. */
object NfcModule {
    private const val FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
        NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V

    private fun hex(b: ByteArray) = b.joinToString(":") { "%02X".format(it) }

    private fun record(r: NdefRecord): JSONObject {
        val o = JSONObject().put("tnf", r.tnf.toInt()).put("type", String(r.type, Charsets.US_ASCII))
            .put("payload", Base64.encodeToString(r.payload, Base64.NO_WRAP))
        r.toUri()?.let { o.put("uri", it.toString()) }
        r.toMimeType()?.let { o.put("mime", it) }
        if (r.tnf == NdefRecord.TNF_WELL_KNOWN && r.type.contentEquals(NdefRecord.RTD_TEXT) && r.payload.isNotEmpty()) {
            val status = r.payload[0].toInt()
            val langLength = status and 0x3F
            val charset = if (status and 0x80 != 0) Charsets.UTF_16 else Charsets.UTF_8
            if (r.payload.size >= 1 + langLength) {
                o.put("lang", String(r.payload, 1, langLength, Charsets.US_ASCII))
                o.put("text", String(r.payload, 1 + langLength, r.payload.size - 1 - langLength, charset))
            }
        }
        return o
    }

    private fun describe(tag: Tag): JSONObject {
        val o = JSONObject().put("id", hex(tag.id)).put("techs", JSONArray(tag.techList.map { it.substringAfterLast('.') }))
        val ndef = Ndef.get(tag)
        if (ndef != null) {
            o.put("ndefType", ndef.type).put("maxSize", ndef.maxSize).put("writable", ndef.isWritable)
            val message = runCatching { ndef.connect(); ndef.ndefMessage }.getOrNull() ?: ndef.cachedNdefMessage
            runCatching { ndef.close() }
            o.put("records", JSONArray(message?.records?.map { record(it) }.orEmpty()))
        } else {
            o.put("formatable", NdefFormatable.get(tag) != null).put("records", JSONArray())
        }
        return o
    }

    private fun build(list: JSONArray): NdefMessage {
        if (list.length() == 0 || list.length() > 20) throw BridgeException("bad_args", "records: 1 a 20 itens")
        val records = (0 until list.length()).map { i ->
            val r = list.getJSONObject(i)
            when {
                r.has("uri") -> NdefRecord.createUri(r.getString("uri"))
                r.has("text") -> NdefRecord.createTextRecord(r.optString("lang", Locale.getDefault().language), r.getString("text"))
                r.has("mime") -> NdefRecord.createMime(r.getString("mime"), Base64.decode(r.optString("payload", ""), Base64.DEFAULT))
                r.has("externalType") -> NdefRecord.createExternal(r.optString("domain", "com.quil"), r.getString("externalType"), Base64.decode(r.optString("payload", ""), Base64.DEFAULT))
                else -> throw BridgeException("bad_args", "Cada registro precisa de uri, text, mime ou externalType")
            }
        }
        return NdefMessage(records.toTypedArray())
    }

    private fun write(tag: Tag, message: NdefMessage) {
        val ndef = Ndef.get(tag)
        try {
            if (ndef != null) {
                ndef.connect()
                try {
                    if (!ndef.isWritable) throw BridgeException("read_only", "Etiqueta protegida contra gravação")
                    if (message.byteArrayLength > ndef.maxSize) throw BridgeException("too_large", "A etiqueta tem só ${ndef.maxSize} bytes")
                    ndef.writeNdefMessage(message)
                } finally {
                    ndef.close()
                }
            } else {
                val f = NdefFormatable.get(tag) ?: throw BridgeException("unsupported", "Esta etiqueta não aceita NDEF")
                f.connect()
                try { f.format(message) } finally { f.close() }
            }
        } catch (e: java.io.IOException) {
            throw BridgeException("nfc_error", "A etiqueta saiu de perto durante a gravação")
        } catch (e: android.nfc.FormatException) {
            throw BridgeException("nfc_error", "Formato recusado pela etiqueta")
        }
    }

    private fun adapter(ctx: BridgeContext): NfcAdapter {
        val activity = ctx.services.host.hostActivity ?: throw BridgeException("unavailable", "NFC só com o app aberto em tela cheia no Quil")
        val a = NfcAdapter.getDefaultAdapter(activity) ?: throw BridgeException("unsupported", "Este aparelho não tem NFC")
        if (!a.isEnabled) throw BridgeException("nfc_off", "Ligue o NFC nas configurações (Quil.system.settings('nfc'))")
        return a
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["nfc.status"] = BridgeMethod { ctx, _ ->
            val a = NfcAdapter.getDefaultAdapter(ctx.services.context)
            JSONObject().put("supported", a != null).put("enabled", a?.isEnabled == true)
        }

        m["nfc.listen"] = BridgeMethod(QuilPermission.NFC) { ctx, _ ->
            val a = adapter(ctx)
            val activity = ctx.services.host.hostActivity!!
            if (ctx.streams.countPrefix("nfc") >= 1) throw BridgeException("busy", "O leitor NFC já está ativo")
            val sid = ctx.streams.newId("nfc")
            val hub = ctx.streams
            withContext(Dispatchers.Main.immediate) {
                a.enableReaderMode(activity, { tag -> hub.emit(sid, "nfc.tag", describe(tag)) }, FLAGS, null)
            }
            hub.registerOrClose(sid, ReaderStream { a.disableReaderMode(activity) }, QuilPermission.NFC)
            JSONObject().put("sid", sid)
        }

        // Espera a próxima etiqueta encostada e grava nela.
        m["nfc.write"] = BridgeMethod(QuilPermission.NFC) { ctx, p ->
            val message = build(p.optJSONArray("records") ?: JSONArray())
            val a = adapter(ctx)
            val activity = ctx.services.host.hostActivity!!
            if (ctx.streams.countPrefix("nfc") >= 1) throw BridgeException("busy", "Pare o leitor NFC antes de gravar")
            val sid = ctx.streams.newId("nfcw")
            val result = CompletableDeferred<Result<String>>()
            withContext(Dispatchers.Main.immediate) {
                a.enableReaderMode(activity, { tag -> result.complete(runCatching { write(tag, message); hex(tag.id) }) }, FLAGS, null)
            }
            ctx.streams.registerOrClose(sid, ReaderStream { a.disableReaderMode(activity); result.complete(Result.failure(BridgeException("cancelled", "Cancelado"))) }, QuilPermission.NFC)
            try {
                val r = withTimeoutOrNull(p.optLong("timeout", 30_000).coerceIn(2_000, 300_000)) { result.await() }
                    ?: throw BridgeException("timeout", "Nenhuma etiqueta encostada a tempo")
                val id = r.getOrThrow()
                ctx.audit("nfc", "write $id")
                JSONObject().put("id", id).put("bytes", message.byteArrayLength)
            } finally {
                ctx.streams.close(sid)
            }
        }
    }
}
