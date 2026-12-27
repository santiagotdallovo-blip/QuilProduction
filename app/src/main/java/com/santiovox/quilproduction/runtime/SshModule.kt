package com.santiovox.quilproduction.runtime

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread

/**
 * Chaves de servidor conhecidas, por app (fora da pasta de dados: o app não as edita). Primeiro uso confia e guarda
 * (TOFU); chave diferente depois disso é recusada (`host_key_changed`). `hostKey` fixa a impressão digital esperada e
 * `strict` recusa servidores desconhecidos.
 */
private class AppHostKeys(private val file: File, private val pinned: String?, private val strict: Boolean) : HostKeyRepository {
    var lastFingerprint: String? = null
    var trustedNow = false

    private fun entries(): List<List<String>> =
        if (file.isFile) file.readLines().mapNotNull { l -> l.split(' ').takeIf { it.size >= 3 } } else emptyList()

    override fun check(host: String, key: ByteArray): Int {
        val fp = SshModule.fingerprint(key)
        lastFingerprint = fp
        if (pinned != null) return if (fp == pinned) HostKeyRepository.OK else HostKeyRepository.CHANGED
        val b64 = Base64.getEncoder().encodeToString(key)
        val known = entries().filter { it[0] == host }
        if (known.any { it[2] == b64 }) return HostKeyRepository.OK
        if (known.isNotEmpty()) return HostKeyRepository.CHANGED
        if (strict) return HostKeyRepository.NOT_INCLUDED
        synchronized(SshModule) {
            file.parentFile?.mkdirs()
            file.appendText("$host ${SshModule.keyType(key)} $b64\n")
        }
        trustedNow = true
        return HostKeyRepository.OK
    }

    override fun add(hostkey: HostKey, ui: UserInfo?) = Unit
    override fun remove(host: String, type: String?) = Unit
    override fun remove(host: String, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID(): String = "quil"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

/** Senha (ou nada) para "password" e "keyboard-interactive". Nunca pergunta nada ao usuário por conta do servidor. */
private class QuietAuth(private val password: String?) : UserInfo, UIKeyboardInteractive {
    override fun getPassphrase(): String? = null
    override fun getPassword(): String? = password
    override fun promptPassword(message: String?): Boolean = password != null
    override fun promptPassphrase(message: String?): Boolean = false
    override fun promptYesNo(message: String?): Boolean = false
    override fun showMessage(message: String?) = Unit
    override fun promptKeyboardInteractive(destination: String?, name: String?, instruction: String?, prompt: Array<String>, echo: BooleanArray): Array<String> =
        Array(prompt.size) { password ?: "" }
}

/** Sessão SSH aberta (encaminhamento de porta ou túnel): fechar o app fecha a sessão. */
private class SshStream(val session: Session, val kind: String, val localPort: Int, val onClose: () -> Unit = {}) : Closeable {
    @Volatile var url: String? = null
    @Volatile var log = StringBuilder()

    override fun close() {
        runCatching { session.disconnect() }
        onClose()
    }
}

/** Um serviço público de túnel por SSH reverso (`ssh -R`), sem conta. */
class TunnelProvider(val id: String, val host: String, val port: Int, val user: String, val remotePort: Int, val url: Regex, val note: String)

/**
 * SSH, SFTP e túneis nativos, sem o Termux e sem o Linux interno: cliente JSch no processo do Quil. A rede passa pela
 * mesma conferência de destino do resto do SDK (internet ou rede local, com permissão), as chaves privadas ficam no
 * cofre do app (não exportáveis para o JavaScript) e as chaves dos servidores são conferidas (TOFU por app).
 */
object SshModule {
    private const val MAX_OUTPUT = 8 * 1024 * 1024
    private const val KEY_PREFIX = "quil.ssh.key."
    private const val MAX_TUNNELS_PER_APP = 4

    val PROVIDERS = listOf(
        // formato medido em 29/11/2026: "https://0dd7ca2908e12f.app.lhr.life"
        TunnelProvider("localhost.run", "localhost.run", 22, "nokey", 80, Regex("https://[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.lhr\\.(?:life|pro)"), "sem conta; o endereço muda a cada conexão"),
        TunnelProvider("pinggy", "a.pinggy.io", 443, "quil", 0, Regex("https://[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.pinggy\\.(?:link|online|io|net)"), "sem conta: 60 minutos por túnel (não testado)"),
        TunnelProvider("serveo", "serveo.net", 22, "quil", 80, Regex("https://[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.serveo(?:usercontent)?\\.(?:net|com)"), "sem conta; pode estar fora do ar (não testado)"),
    )

    init {
        // o Android não traz EdDSA para o JSch: sem isto, servidores só com chave ed25519 são recusados (medido)
        JSch.setConfig("ssh-ed25519", Ed25519Verify::class.java.name)
        // só na build de depuração: a conversa SSH (sem senhas nem chaves) no logcat, etiqueta QuilJSch
        if (com.santiovox.quilproduction.BuildConfig.DEBUG) JSch.setLogger(object : com.jcraft.jsch.Logger {
            override fun isEnabled(level: Int) = level >= com.jcraft.jsch.Logger.INFO
            override fun log(level: Int, message: String?) { android.util.Log.d("QuilJSch", message.orEmpty()) }
        })
    }

    fun fingerprint(key: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key))

    fun keyType(blob: ByteArray): String = runCatching {
        val n = ((blob[0].toInt() and 0xff) shl 24) or ((blob[1].toInt() and 0xff) shl 16) or ((blob[2].toInt() and 0xff) shl 8) or (blob[3].toInt() and 0xff)
        String(blob, 4, n, Charsets.US_ASCII)
    }.getOrDefault("unknown")

    private fun knownHostsFile(ctx: BridgeContext) = File(ctx.services.repo.appDir(ctx.app.id), "ssh/known_hosts")

    private fun keyName(raw: String): String {
        val n = raw.ifBlank { "id" }
        if (!Regex("[A-Za-z0-9_.-]{1,40}").matches(n)) throw BridgeException("bad_args", "Nome de chave: letras, números, _ . - (até 40)")
        return n
    }

    private class Opened(val session: Session, val hostKeys: AppHostKeys, val host: String)

    /** Entrega ao JSch o primeiro endereço que responder entre os que o guarda de rede conferiu (o endereço do `getSession` é só o primeiro). */
    private class FailoverSockets(private val candidates: List<java.net.InetAddress>, private val totalMs: Int) : com.jcraft.jsch.SocketFactory {
        override fun createSocket(host: String?, port: Int): java.net.Socket = NetAccess.connectAny(candidates, port, totalMs)
        override fun getInputStream(socket: java.net.Socket): InputStream = socket.getInputStream()
        override fun getOutputStream(socket: java.net.Socket): java.io.OutputStream = socket.getOutputStream()
    }

    /** Abre a sessão: confere destino e permissão, autentica e verifica a chave do servidor. */
    private suspend fun open(ctx: BridgeContext, p: JSONObject, defaultUser: String? = null): Opened {
        val host = p.optString("host", "").trim()
        if (host.isEmpty() || host.length > 253) throw BridgeException("bad_args", "Informe host")
        val port = p.optInt("port", 22)
        if (port !in 1..65535) throw BridgeException("bad_port", "Porta inválida")
        val user = p.optString("user", defaultUser ?: "").trim()
        if (user.isEmpty() || user.length > 64 || user.any { it.isWhitespace() }) throw BridgeException("bad_args", "Informe user")
        NetAccess.throttle(ctx.app.id)
        val target = NetAccess.targetFor(ctx, host)
        val jsch = JSch()
        p.optString("identity", "").takeIf { it.isNotEmpty() }?.let { name ->
            val prv = withContext(Dispatchers.IO) { SecretVault.of(ctx).useFor(KEY_PREFIX + keyName(name), host) }
            jsch.addIdentity(name, prv.toByteArray(Charsets.US_ASCII), null, null)
        }
        p.optString("privateKey", "").takeIf { it.isNotEmpty() }?.let { pem ->
            if (pem.length > 32_000) throw BridgeException("bad_args", "privateKey grande demais")
            jsch.addIdentity("app", pem.toByteArray(Charsets.US_ASCII), null, p.optString("passphrase", "").takeIf { it.isNotEmpty() }?.toByteArray())
        }
        val password = p.optString("password", "").takeIf { it.isNotEmpty() }
        val alias = if (port == 22) host.lowercase() else "[${host.lowercase()}]:$port"
        val keys = AppHostKeys(knownHostsFile(ctx), p.optString("hostKey", "").takeIf { it.isNotEmpty() }, p.optBoolean("strict", false))
        jsch.hostKeyRepository = keys
        val session = jsch.getSession(user, target.address.hostAddress, port)
        session.setHostKeyAlias(alias)
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("PreferredAuthentications", "publickey,keyboard-interactive,password")
        session.userInfo = QuietAuth(password)
        session.timeout = p.optInt("connectTimeout", 15_000).coerceIn(2_000, 60_000)
        // vários registros A: tenta o próximo endereço (já conferido pelo guarda) quando o primeiro não responde
        session.setSocketFactory(FailoverSockets(target.candidates, session.timeout))
        withContext(Dispatchers.IO) {
            try {
                session.connect(session.timeout)
            } catch (e: JSchException) {
                val m = e.message.orEmpty()
                throw when {
                    "HostKey has been changed" in m || "reject HostKey" in m && keys.lastFingerprint != null ->
                        BridgeException("host_key_changed", "A chave do servidor $alias não é a esperada (${keys.lastFingerprint}). Possível ataque ou servidor reinstalado: confira e use Quil.ssh.forgetHost.")
                    "UnknownHostKey" in m -> BridgeException("host_key_unknown", "Servidor desconhecido ($alias, ${keys.lastFingerprint}) e strict: true")
                    "Auth fail" in m || "Auth cancel" in m -> BridgeException("auth_failed", "O servidor recusou a autenticação de $user")
                    "timeout" in m.lowercase() -> BridgeException("timeout", "Sem resposta de $host:$port")
                    else -> BridgeException("ssh_error", m.take(300).ifBlank { "Falha na conexão SSH" })
                }
            }
        }
        // O prazo de conexão vira prazo de LEITURA do socket: sem keepalive, um comando calado por ~30 s derrubaria a
        // sessão (o JSch desiste no segundo prazo vencido). Com keepalive, a resposta do servidor zera a contagem.
        session.setServerAliveInterval(15_000)
        session.setServerAliveCountMax(4)
        ctx.audit("ssh", "conectou $user@$alias${if (keys.trustedNow) " (chave nova guardada)" else ""}")
        return Opened(session, keys, alias)
    }

    private fun readAll(input: InputStream, out: ByteArrayOutputStream, truncated: BooleanArray) = thread(isDaemon = true, name = "quil-ssh-read") {
        val b = ByteArray(16 * 1024)
        runCatching {
            while (true) {
                val n = input.read(b)
                if (n < 0) break
                if (out.size() + n <= MAX_OUTPUT) out.write(b, 0, n) else truncated[0] = true
            }
        }
    }

    private fun privatePath(p: JSONObject, key: String) = JSONObject().put("scope", "private").put("path", p.optString(key, ""))

    /** Falha de canal (servidor sem SFTP, comando recusado) vira erro do SSH, não "erro interno". */
    private inline fun <T> channel(what: String, block: () -> T): T = try {
        block()
    } catch (e: JSchException) {
        throw BridgeException("ssh_error", "$what: ${e.message?.take(200) ?: "falhou"}")
    }

    private fun sftpError(e: SftpException): BridgeException = when (e.id) {
        ChannelSftp.SSH_FX_NO_SUCH_FILE -> BridgeException("not_found", "Não existe no servidor")
        ChannelSftp.SSH_FX_PERMISSION_DENIED -> BridgeException("permission_denied", "O servidor negou o acesso")
        else -> BridgeException("sftp_error", e.message?.take(200) ?: "Falha no SFTP")
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["ssh.native.info"] = BridgeMethod { ctx, _ ->
            val names = withContext(Dispatchers.IO) { SecretVault.of(ctx).keys().filter { it.startsWith(KEY_PREFIX) }.map { it.removePrefix(KEY_PREFIX) } }
            JSONObject().put("available", true).put("keys", JSONArray(names))
                .put("defaultEngine", NativeRuntimeModule.defaultEngine(ctx.app))
                .put("providers", JSONArray(PROVIDERS.map { JSONObject().put("id", it.id).put("host", it.host).put("note", it.note) }))
        }

        // Par de chaves: a privada vai para o cofre do app (não exportável), a pública volta para pôr no servidor.
        m["ssh.native.keygen"] = BridgeMethod { ctx, p ->
            val name = keyName(p.optString("name", "id"))
            val type = p.optString("type", "ecdsa")
            withContext(Dispatchers.IO) {
                val vault = SecretVault.of(ctx)
                val existing = runCatching { vault.info(KEY_PREFIX + name) }.getOrNull()
                if (existing != null && !p.optBoolean("replace", false)) throw BridgeException("already_exists", "Já existe a chave '$name' (use replace: true)")
                val jsch = JSch()
                val pair = when (type) {
                    "ecdsa" -> KeyPair.genKeyPair(jsch, KeyPair.ECDSA, 256)
                    "rsa" -> KeyPair.genKeyPair(jsch, KeyPair.RSA, 3072)
                    else -> throw BridgeException("bad_args", "type: ecdsa (padrão) ou rsa")
                }
                val prv = ByteArrayOutputStream().also { pair.writePrivateKey(it) }.toString("US-ASCII")
                val pub = ByteArrayOutputStream().also { pair.writePublicKey(it, "quil-${ctx.app.id.take(8)}-$name") }.toString("US-ASCII").trim()
                val blob = pair.publicKeyBlob
                pair.dispose()
                vault.set(KEY_PREFIX + name, prv, SecretPolicy(exportable = false))
                ctx.audit("ssh", "chave $name ($type) criada")
                JSONObject().put("identity", name).put("publicKey", pub).put("fingerprint", fingerprint(blob)).put("type", type)
            }
        }

        m["ssh.native.deleteKey"] = BridgeMethod { ctx, p ->
            val name = keyName(p.optString("name", ""))
            JSONObject().put("deleted", withContext(Dispatchers.IO) { SecretVault.of(ctx).delete(KEY_PREFIX + name) })
        }

        m["ssh.native.forgetHost"] = BridgeMethod { ctx, p ->
            val host = p.optString("host", "").lowercase()
            val port = p.optInt("port", 22)
            val alias = if (port == 22) host else "[$host]:$port"
            val removed = withContext(Dispatchers.IO) {
                synchronized(SshModule) {
                    val f = knownHostsFile(ctx)
                    if (!f.isFile) return@synchronized 0
                    val lines = f.readLines()
                    val keep = lines.filterNot { it.substringBefore(' ') == alias }
                    f.writeText(keep.joinToString("") { "$it\n" })
                    lines.size - keep.size
                }
            }
            ctx.audit("ssh", "esqueceu a chave de $alias")
            JSONObject().put("removed", removed)
        }

        m["ssh.native.exec"] = BridgeMethod { ctx, p ->
            val command = p.optString("command", "")
            if (command.isBlank() || command.length > 64_000) throw BridgeException("bad_args", "Informe command (até 64 mil caracteres)")
            val timeout = p.optLong("timeout", 120_000).coerceIn(1_000, 3_600_000)
            val o = open(ctx, p)
            try {
                withContext(Dispatchers.IO) {
                    val ch = o.session.openChannel("exec") as ChannelExec
                    ch.setCommand(command)
                    val stdin = p.optString("stdin", "").takeIf { p.has("stdin") && !p.isNull("stdin") }
                    ch.inputStream = stdin?.byteInputStream() ?: ByteArray(0).inputStream()
                    val out = ByteArrayOutputStream()
                    val err = ByteArrayOutputStream()
                    val truncated = BooleanArray(1)
                    val stdout = ch.inputStream
                    val stderr = ch.errStream
                    channel("O servidor recusou o comando") { ch.connect(15_000) }
                    val r1 = readAll(stdout, out, truncated)
                    val r2 = readAll(stderr, err, truncated)
                    val end = System.currentTimeMillis() + timeout
                    while (!ch.isClosed && System.currentTimeMillis() < end) Thread.sleep(20)
                    val timedOut = !ch.isClosed
                    if (timedOut) runCatching { ch.sendSignal("KILL") }
                    ch.disconnect()
                    r1.join(2_000)
                    r2.join(2_000)
                    JSONObject().put("exitCode", if (timedOut) -1 else ch.exitStatus).put("ok", !timedOut && ch.exitStatus == 0)
                        .put("stdout", out.toString("UTF-8")).put("stderr", err.toString("UTF-8")).put("timedOut", timedOut)
                        .put("truncated", truncated[0]).put("hostKey", o.hostKeys.lastFingerprint).put("engine", "native")
                }
            } finally {
                o.session.disconnect()
            }
        }

        // SFTP: os arquivos locais são sempre da pasta privada do app (Quil.fs).
        m["ssh.native.sftp"] = BridgeMethod { ctx, p ->
            val op = p.optString("op", "")
            val remote = p.optString("remote", "")
            if (op !in setOf("list", "stat", "get", "put", "remove", "mkdir", "rmdir", "rename")) throw BridgeException("bad_args", "op: list, stat, get, put, remove, mkdir, rmdir ou rename")
            if (remote.isEmpty() && op != "list") throw BridgeException("bad_args", "Informe remote")
            val local = if (op == "get" || op == "put") FsModule.resolve(ctx, privatePath(p, "local")) else null
            val o = open(ctx, p)
            try {
                withContext(Dispatchers.IO) {
                    val ch = o.session.openChannel("sftp") as ChannelSftp
                    channel("O servidor não ofereceu SFTP") { ch.connect(15_000) }
                    try {
                        when (op) {
                            "list" -> {
                                @Suppress("UNCHECKED_CAST")
                                val v = ch.ls(remote.ifEmpty { "." }) as java.util.Vector<ChannelSftp.LsEntry>
                                JSONObject().put("entries", JSONArray(v.filter { it.filename != "." && it.filename != ".." }.take(10_000).map {
                                    JSONObject().put("name", it.filename).put("isDir", it.attrs.isDir).put("size", it.attrs.size).put("mtime", it.attrs.mTime * 1000L)
                                        .put("permissions", it.attrs.permissionsString)
                                }))
                            }
                            "stat" -> ch.stat(remote).let { a -> JSONObject().put("exists", true).put("isDir", a.isDir).put("size", a.size).put("mtime", a.mTime * 1000L) }
                            "get" -> {
                                FsModule.checkQuota(ctx)
                                local!!.parentFile?.mkdirs()
                                val tmp = File(local.parentFile, ".${local.name}.quil-tmp")
                                tmp.outputStream().use { ch.get(remote, it) }
                                if (!tmp.renameTo(local)) { tmp.copyTo(local, overwrite = true); tmp.delete() }
                                JSONObject().put("size", local.length())
                            }
                            "put" -> {
                                if (!local!!.isFile) throw BridgeException("not_found", "Arquivo local não encontrado")
                                local.inputStream().use { ch.put(it, remote) }
                                JSONObject().put("size", local.length())
                            }
                            "remove" -> { ch.rm(remote); JSONObject() }
                            "mkdir" -> { ch.mkdir(remote); JSONObject() }
                            "rmdir" -> { ch.rmdir(remote); JSONObject() }
                            else -> {
                                val to = p.optString("to", "")
                                if (to.isEmpty()) throw BridgeException("bad_args", "Informe to")
                                ch.rename(remote, to)
                                JSONObject()
                            }
                        }.put("hostKey", o.hostKeys.lastFingerprint)
                    } catch (e: SftpException) {
                        if (op == "stat" && e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) JSONObject().put("exists", false) else throw sftpError(e)
                    } finally {
                        ch.disconnect()
                    }
                }
            } finally {
                o.session.disconnect()
            }.also { ctx.audit("sftp", "$op ${remote.take(120)}") }
        }

        // ssh -L: 127.0.0.1:localPort deste aparelho leva a remoteHost:remotePort visto do servidor.
        m["ssh.native.forward"] = BridgeMethod(QuilPermission.NETWORK_SERVER) { ctx, p ->
            val lport = p.optInt("localPort", 0)
            if (lport != 0 && lport !in 1024..65535) throw BridgeException("bad_port", "localPort: 1024 a 65535 (ou 0)")
            val rhost = p.optString("remoteHost", "127.0.0.1")
            val rport = p.optInt("remotePort", -1)
            if (rport !in 1..65535) throw BridgeException("bad_port", "remotePort inválida")
            val o = open(ctx, p)
            val actual = try {
                withContext(Dispatchers.IO) { o.session.setPortForwardingL("127.0.0.1", lport, rhost, rport) }
            } catch (e: JSchException) {
                o.session.disconnect()
                throw BridgeException("port_in_use", e.message?.take(160) ?: "Não foi possível abrir a porta")
            }
            o.session.setServerAliveInterval(30_000)
            val sid = ctx.streams.newId("sshf")
            ctx.streams.registerOrClose(sid, SshStream(o.session, "forward", actual), QuilPermission.NETWORK_SERVER)
            ctx.audit("ssh", "encaminhamento 127.0.0.1:$actual -> $rhost:$rport via ${o.host}")
            JSONObject().put("sid", sid).put("localPort", actual).put("hostKey", o.hostKeys.lastFingerprint)
        }

        // Link público por SSH reverso (localhost.run, pinggy, serveo ou um servidor seu), só para uma porta do próprio app.
        m["tunnel.ssh.start"] = BridgeMethod(QuilPermission.NETWORK_SERVER) { ctx, p ->
            val port = p.optInt("port", -1)
            if (port !in 1..65535) throw BridgeException("bad_port", "Porta inválida")
            if (!ctx.streams.ownsLocalPort(port)) {
                throw BridgeException("not_owner", "A porta $port não é de um servidor deste app (abra com Quil.server.start, Quil.tcp.listen ou Quil.linux.expose)")
            }
            if (ctx.streams.countPrefix("tun") >= MAX_TUNNELS_PER_APP) throw BridgeException("limit_reached", "No máximo $MAX_TUNNELS_PER_APP links públicos por app")
            val providerId = p.optString("provider", "localhost.run")
            val provider = PROVIDERS.firstOrNull { it.id == providerId }
            if (provider == null && providerId != "ssh") throw BridgeException("bad_args", "provider: ${PROVIDERS.joinToString { it.id }}, ssh, cloudflare ou termux")
            val label = provider?.host ?: p.optString("host", "")
            val ok = ctx.services.host.confirm(
                "Link público",
                "«${ctx.app.name}» quer criar um link PÚBLICO na internet para a porta $port deste aparelho, passando por $label. " +
                    "Qualquer pessoa com o link poderá acessar o que estiver nessa porta, e o serviço do túnel vê o tráfego.",
                "Publicar",
            )
            if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
            val conn = JSONObject(p.toString())
            if (provider != null) conn.put("host", provider.host).put("port", provider.port).put("user", p.optString("user", provider.user))
            else conn.put("port", p.optInt("sshPort", 22))
            val o = open(ctx, conn)
            val remotePort = provider?.remotePort ?: p.optInt("remotePort", 8080)
            val stream = SshStream(o.session, "tunnel", port)
            try {
                withContext(Dispatchers.IO) {
                    o.session.setServerAliveInterval(30_000)
                    o.session.setPortForwardingR(if (provider == null) p.optString("bind", "localhost") else "localhost", remotePort, "127.0.0.1", port)
                    if (provider != null) {
                        // o endereço público vem no texto do serviço, num canal de shell
                        val shell = o.session.openChannel("shell") as ChannelShell
                        shell.setPty(false)
                        val input = shell.inputStream
                        // Medido no localhost.run (servidor russh): ele nunca confirma o pedido de shell, mas escreve o
                        // endereço no canal. O OpenSSH não espera a confirmação; o JSch espera. Então o pedido vai numa
                        // linha de execução à parte (sem prazo: termina quando a sessão fecha) e o texto é lido aqui.
                        thread(isDaemon = true, name = "quil-tunnel-open") { runCatching { shell.connect() } }
                        val found = java.util.concurrent.CompletableFuture<String>()
                        thread(isDaemon = true, name = "quil-tunnel") {
                            val b = ByteArray(4096)
                            runCatching {
                                while (true) {
                                    val n = input.read(b)
                                    if (n < 0) break
                                    synchronized(stream) {
                                        stream.log.append(String(b, 0, n, Charsets.UTF_8).replace(Regex("\u001B\\[[0-9;?]*[A-Za-z]"), ""))
                                        if (stream.log.length > 16_000) stream.log.delete(0, stream.log.length - 8_000)
                                        provider.url.find(stream.log)?.let { found.complete(it.value) }
                                    }
                                }
                            }
                            found.complete("")
                        }
                        val url = runCatching { found.get(25, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault("")
                        if (url.isEmpty()) {
                            val text = synchronized(stream) { stream.log.toString() }.replace(Regex("[\\s▀-▟]+"), " ").trim()
                            throw BridgeException("tunnel_failed", "${provider.id} não devolveu um endereço: ${text.takeLast(1500).ifBlank { "sem resposta" }}")
                        }
                        stream.url = url
                    } else {
                        stream.url = "${p.optString("host")}:$remotePort"
                    }
                }
            } catch (e: Exception) {
                stream.close()
                throw if (e is BridgeException) e else BridgeException("tunnel_failed", e.message?.take(300) ?: "Falha no túnel")
            }
            val sid = ctx.streams.newId("tun")
            ctx.streams.registerOrClose(sid, stream, QuilPermission.NETWORK_SERVER, QuilPermission.NETWORK_INTERNET)
            ctx.audit("tunnel", "porta $port -> ${stream.url} (${provider?.id ?: o.host})")
            JSONObject().put("sid", sid).put("url", stream.url).put("port", port).put("provider", provider?.id ?: "ssh").put("hostKey", o.hostKeys.lastFingerprint)
        }

        // Confirmação do usuário para o link público feito fora daqui (cloudflared no Linux interno).
        m["tunnel.confirm"] = BridgeMethod(QuilPermission.NETWORK_SERVER) { ctx, p ->
            val port = p.optInt("port", -1)
            if (port !in 1..65535) throw BridgeException("bad_port", "Porta inválida")
            val via = p.optString("via", "um serviço de túnel").take(80)
            val ok = ctx.services.host.confirm(
                "Link público",
                "«${ctx.app.name}» quer criar um link PÚBLICO na internet para a porta $port, passando por $via. " +
                    "Qualquer pessoa com o link poderá acessar o que estiver nessa porta.",
                "Publicar",
            )
            if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
            ctx.audit("tunnel", "confirmado: porta $port via $via")
            JSONObject()
        }

        m["tunnel.ssh.status"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? SshStream ?: return@BridgeMethod JSONObject().put("active", false)
            JSONObject().put("active", s.session.isConnected).put("url", s.url).put("port", s.localPort).put("log", synchronized(s) { s.log.takeLast(2_000).toString() })
        }
    }
}
