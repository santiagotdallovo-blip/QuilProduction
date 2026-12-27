package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.data.freeBytes
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Recebe arquivos pelo navegador de outro aparelho da mesma rede: a tela mostra um endereço, a pessoa abre no celular ou no computador, escolhe o
 * arquivo e ele chega em [dir]. Sem o Quil do outro lado e sem servidor de fora. Os arquivos vêm em pedaços de 1 MB, que podem ser repetidos.
 *
 * Só aceita a rede local, só com o código de quatro letras mostrado na tela (oito erros bloqueiam o aparelho que tentou) e só por endereço
 * numérico, para uma página da internet não alcançar este servidor por um nome que aponte para cá. O conteúdo vai por HTTP, sem cifra: a tela avisa.
 */
class FileInbox(private val dir: File, private val multiple: Boolean, private val on: () -> Unit = {}) : ServerHandler, Closeable {
    class Item(val id: String, val name: String, val total: Long, val file: File) {
        @Volatile var received = 0L; internal set
        @Volatile var done = false; internal set
    }

    val code: String = SecureRandom().let { r -> String(CharArray(4) { LETTERS[r.nextInt(LETTERS.length)] }) }
    val items = CopyOnWriteArrayList<Item>()
    private val wrong = ConcurrentHashMap<String, AtomicInteger>()
    private val allWrong = AtomicInteger()
    private var server: MiniServer? = null
    var port = -1; private set

    fun start(): FileInbox {
        for (p in intArrayOf(8080, 8088, 0)) {
            val s = MiniServer(p, this, maxBody = PIECE, maxConnections = 12, maxWebSockets = 0, rateLimitPer10s = 2_000)
            port = try { s.start() } catch (e: java.io.IOException) { s.close(); if (p == 0) throw e; continue }
            server = s
            break
        }
        return this
    }

    override fun close() { server?.close(); server = null }

    override fun acceptConnection(remote: InetAddress) = remote.isSiteLocalAddress || remote.isLinkLocalAddress || remote.isLoopbackAddress

    override fun handle(req: HttpRequest): HttpReply {
        val host = req.headers["host"].orEmpty()
        if (!HOST.matches(host)) return say(403, "Abra pelo endereço mostrado na tela.")
        val path = req.path.trim('/').split('/')
        val read = req.method == "GET" || req.method == "HEAD"
        if (path[0].isEmpty()) return if (read) html(ASK) else say(405, "Método não aceito.")
        if (!CODE.matches(path[0])) return say(404, "Não existe.") // favicon.ico e afins não contam como erro de código
        val from = wrong.getOrPut(req.remote.hostAddress.orEmpty()) { AtomicInteger() }
        if (from.get() >= MAX_WRONG || allWrong.get() >= MAX_WRONG * 25) return say(429, "Códigos errados demais. Feche a tela no outro aparelho e abra de novo.")
        if (!path[0].equals(code, ignoreCase = true)) { from.incrementAndGet(); allWrong.incrementAndGet(); return say(404, "Código errado. Confira as quatro letras na tela.") }
        return when {
            path.size == 1 && read -> html(if (multiple) PAGE else PAGE.replace(" multiple>", ">").replace("Escolher arquivos", "Escolher o arquivo"))
            path.size == 2 && path[1] == "parte" && req.method == "POST" ->
                if (req.headers["origin"].let { it != null && it != "http://$host" }) say(403, "Pedido de outra página.") else piece(req)
            else -> say(404, "Não existe.")
        }
    }

    @Synchronized private fun piece(req: HttpRequest): HttpReply {
        val q = req.query.split('&').associate { it.substringBefore('=') to runCatching { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("") }
        val id = q["id"].orEmpty(); val at = q["de"]?.toLongOrNull() ?: -1; val total = q["total"]?.toLongOrNull() ?: -1
        if (!ID.matches(id) || at < 0 || total < 0 || req.body.size > total) return say(400, "Pedido inválido.")
        val item = items.firstOrNull { it.id == id } ?: run {
            if (at != 0L) return say(409, "0")
            if (!multiple && items.any { it.done }) return say(410, "O outro aparelho já recebeu um arquivo.")
            if (items.size >= MAX_FILES) return say(413, "Arquivos demais. Junte tudo num .zip.")
            if (total > MAX_BYTES || total + RESERVE > dir.freeBytes) return say(413, "Não cabe no outro aparelho.")
            val folder = File(dir, id).apply { mkdirs() }
            Item(id, cleanName(q["nome"].orEmpty()), total, File(folder, cleanName(q["nome"].orEmpty()))).also { items += it }
        }
        if (item.total != total) return say(400, "Pedido inválido.")
        if (at != item.received) return say(409, item.received.toString()) // pedaço repetido: a página continua do ponto certo
        if (at + req.body.size > total) return say(400, "Pedido inválido.")
        FileOutputStream(item.file, true).use { it.channel.truncate(at); it.write(req.body) } // sobra de uma gravação que falhou no meio não entra no arquivo
        item.received += req.body.size
        if (item.received == total) item.done = true
        on()
        return say(200, item.received.toString())
    }

    private fun say(status: Int, text: String) = HttpReply(status, SAFE, text.toByteArray(), contentType = "text/plain; charset=utf-8")
    private fun html(text: String) = HttpReply(200, SAFE, text.toByteArray(), contentType = "text/html; charset=utf-8")

    companion object {
        const val PIECE = 1024 * 1024
        const val MAX_FILES = 200
        const val MAX_BYTES = 2L shl 30
        const val MAX_WRONG = 8
        private const val RESERVE = 200L shl 20
        private const val LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // sem I, O, 0 e 1, que se confundem
        private val CODE = Regex("[A-Za-z0-9]{4}")
        private val ID = Regex("[a-z0-9]{8,32}")
        private val HOST = Regex("(\\d{1,3}(\\.\\d{1,3}){3}|localhost)(:\\d{1,5})?")
        private val SAFE = mapOf(
            "Cache-Control" to "no-store", "X-Frame-Options" to "DENY", "Referrer-Policy" to "no-referrer",
            "Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'",
        )

        /** Só o nome, sem pasta nem caractere que o Android ou o Windows recusem. */
        fun cleanName(name: String): String = name.substringAfterLast('/').substringAfterLast('\\').map { if (it < ' ' || it == '\u007f' || it in "<>:\"|?*") '_' else it }.joinToString("")
            .trim().trim('.').let { if (it.length > 120) it.take(100) + it.takeLast(20) else it }.ifEmpty { "arquivo" }

        private const val HEAD = "<!doctype html><html lang=\"pt-BR\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Enviar para o Quil</title>" +
            "<style>body{margin:0;background:#0c0e13;color:#e6e8ef;font:17px/1.5 system-ui,sans-serif}main{max-width:36rem;margin:auto;padding:24px 20px}h1{font-size:1.5rem;line-height:1.2}" +
            "input[type=file]{position:absolute;opacity:0;width:1px;height:1px}label.b,button{display:block;box-sizing:border-box;width:100%;padding:14px;border:0;border-radius:14px;background:#8b7cff;color:#14102e;font:600 1.05rem system-ui;text-align:center;cursor:pointer}" +
            "input:focus-visible+label,button:focus-visible,summary:focus-visible{outline:3px solid #fff;outline-offset:2px}textarea,input.t{box-sizing:border-box;width:100%;margin:12px 0;padding:12px;border:1px solid #4a5166;border-radius:12px;background:#151923;color:inherit;font:15px ui-monospace,monospace}" +
            "input.t{font-size:1.6rem;text-align:center;letter-spacing:.3em;text-transform:uppercase}summary{padding:18px 0;cursor:pointer}ul{list-style:none;margin:20px 0;padding:0}li{padding:12px 0;border-top:1px solid #2b3040;overflow-wrap:anywhere}progress{display:block;width:100%;margin-top:6px;accent-color:#8b7cff}</style>"

        private const val ASK = HEAD + "<main><h1>Digite o código</h1><p>São as quatro letras no fim do endereço mostrado na tela do Quil.</p>" +
            "<form id=\"f\"><input class=\"t\" id=\"c\" maxlength=\"4\" autocapitalize=\"characters\" autocomplete=\"off\" aria-label=\"Código\" autofocus><button>Continuar</button></form></main>" +
            "<script>f.onsubmit=e=>{e.preventDefault();const v=c.value.trim();if(v.length===4)location.href='/'+v}</script></html>"

        private const val PAGE = HEAD + "<main><h1>Enviar para o Quil</h1><p>O que você enviar aparece na tela do outro aparelho, que mostra o conteúdo antes de instalar.</p>" +
            "<input id=\"f\" type=\"file\" multiple><label class=\"b\" for=\"f\">Escolher arquivos</label>" +
            "<details><summary>Colar um código em vez de enviar arquivo</summary><textarea id=\"t\" rows=\"9\" aria-label=\"Código do app\" spellcheck=\"false\"></textarea><button id=\"e\" type=\"button\">Enviar o código</button></details>" +
            "<ul id=\"l\" aria-live=\"polite\"></ul></main><script>" +
            "const P=1048576,base=location.pathname.replace(/\\/$/,'')+'/parte',$=i=>document.getElementById(i);" +
            "async function manda(a,nome){const li=document.createElement('li'),b=document.createElement('progress');li.textContent=nome;b.max=a.size||1;b.value=0;li.append(b);$('l').append(li);" +
            "const id=[...crypto.getRandomValues(new Uint8Array(8))].map(x=>x.toString(16).padStart(2,'0')).join('');let de=0,falhas=0;" +
            "do{try{const r=await fetch(base+'?id='+id+'&de='+de+'&total='+a.size+'&nome='+encodeURIComponent(nome),{method:'POST',body:a.slice(de,de+P)}),t=await r.text();" +
            "if(r.status===200||r.status===409){de=+t;falhas=0;b.value=de}else{li.textContent=nome+': '+t;return}}" +
            "catch(e){if(++falhas>5){li.textContent=nome+': a conexão caiu. Confira se os dois aparelhos estão na mesma rede e tente de novo.';return}await new Promise(r=>setTimeout(r,1000*falhas))}}while(de<a.size);" +
            "li.textContent=nome+': enviado'}" +
            "$('f').onchange=async()=>{const x=[...$('f').files];$('f').value='';for(const a of x)await manda(a,a.name)};" +
            "$('e').onclick=()=>{const t=$('t').value;if(t.trim())manda(new Blob([t]),/<[a-z!]/i.test(t)?'colado.html':'colado.txt')}</script></html>"
    }
}
