package com.santiovox.quilproduction.runtime

import android.app.ActivityManager
import android.content.Context
import android.content.res.AssetManager
import com.santiovox.quilproduction.permissions.QuilPermission
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.io.InputStream

/**
 * Linux interno do Quil, sem Termux: uma máquina virtual x86 (v86) que roda na própria página do app, com Alpine
 * Linux. A máquina só alcança o que a página alcançaria: a rede dela passa por `Quil.tcp`/`Quil.net` (permissões de
 * rede do app) e o disco fica no armazenamento web da origem do app.
 *
 * Os arquivos vão no APK (assets/linux) e são servidos em `/_quil/linux/…` só para o app com a permissão `linux`.
 */
object LinuxModule {
    const val PREFIX = "/_quil/linux/"
    const val ENGINE = "v86 0.5.494"
    const val MIN_MEMORY_MB = 96
    const val MAX_MEMORY_MB = 768

    /** Arquivos servidos (lista fechada: nada fora dela sai do APK por este caminho). */
    private val FILES = setOf(
        "libv86.mjs", "v86.wasm", "seabios.bin", "vgabios.bin", "vmlinuz-virt", "initramfs-virt", "base.json",
        "pacotes.json", "worker.js", "vm.js", "disk.js", "agent.js", "network.js", "base.pack",
        "xterm.js", "xterm.css", "addon-fit.js",
    )

    class Image(val chunkSize: Int, val diskBytes: Long, val digest: String)

    @Volatile
    private var cached: Image? = null

    fun image(assets: AssetManager): Image = cached ?: synchronized(this) {
        cached ?: parseIndex(assets.open("linux/base.json").use { String(it.readBytes()) }).also { cached = it }
    }

    /** Cabeçalho do índice do disco (ver tools/linux/empacotar.py); os blocos são lidos pelo próprio motor. */
    fun parseIndex(text: String): Image {
        val j = JSONObject(text)
        require(j.getInt("formato") == 1) { "formato de disco desconhecido" }
        return Image(j.getInt("bloco"), j.getLong("tamanho"), j.getString("sha256"))
    }

    /** Conteúdo de um pedido a `/_quil/linux/<rest>`, ou null se não existe. */
    fun open(assets: AssetManager, rest: String): InputStream? {
        if (rest !in FILES) return null
        return try {
            assets.open("linux/$rest")
        } catch (_: IOException) {
            null
        }
    }

    fun mime(rest: String): String = when (rest.substringAfterLast('.', "")) {
        "js", "mjs" -> "text/javascript"
        "wasm" -> "application/wasm"
        "json" -> "application/json"
        "css" -> "text/css"
        else -> "application/octet-stream"
    }

    /** Memória sugerida para a máquina: um doze avos da RAM do aparelho, entre 128 e 384 MB. */
    fun suggestedMemoryMb(totalBytes: Long): Int = (totalBytes / 1048576 / 12).toInt().coerceIn(128, 384)

    private fun totalMemory(context: Context): Long {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return info.totalMem
    }

    /**
     * Qual Linux o app usa. O app Termux é opcional: apps que só declaram `termux` usam, sem ele, o Termux interno do Quil
     * (4.5.0, [TermuxInternal]); a máquina virtual com a compatibilidade de caminhos fica para quando o interno não veio
     * para o processador (e para quem pede `backend: 'linux'`).
     */
    fun choose(declared: Set<String>, nativeTrusted: Boolean): Pair<String, Boolean> {
        val linux = QuilPermission.LINUX.id in declared
        val termux = QuilPermission.TERMUX.id in declared
        return when {
            linux -> "quil" to false
            // V5: o app Termux não é mais usado; o Linux nativo (identidade do Quil) só com o modo de código confiável
            termux && nativeTrusted -> "termux-internal" to false
            else -> "quil" to termux // segundo valor: preparar a compatibilidade com o Termux dentro da máquina
        }
    }

    private fun describe(ctx: BridgeContext): JSONObject {
        val image = image(ctx.services.context.assets)
        val (backend, termuxCompat) = choose(
            ctx.app.declaredPermissions,
            TrustedMode.enabled(ctx.services.context) && TermuxInternal.available(ctx.services.context),
        )
        return JSONObject()
            .put("backend", backend)
            // quem instala os pacotes do sistema neste motor: "apk" (Linux do Quil e máquina virtual) ou "dpkg" (ambiente antigo do Termux)
            .put("packages", if (backend == "termux-internal" && LinuxBase.usesOld(TermuxInternal.paths(ctx.services.context, ctx.app.id).base)) "dpkg" else "apk")
            .put("termuxCompat", termuxCompat)
            .put("engine", ENGINE)
            .put("distro", "Alpine Linux 3.24")
            .put("arch", "x86 (i686, 32 bits, emulado)")
            .put("diskBytes", image.diskBytes)
            .put("imageSha256", image.digest)
            .put("memoryMb", suggestedMemoryMb(totalMemory(ctx.services.context)))
            .put("minMemoryMb", MIN_MEMORY_MB)
            .put("maxMemoryMb", MAX_MEMORY_MB)
            .put("url", PREFIX)
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        // Não precisa de permissão: só descreve o que existe.
        m["linux.info"] = BridgeMethod { ctx, _ -> describe(ctx) }
        // Pede a permissão e abre uma sessão: revogar a permissão avisa a página, que desliga a máquina.
        m["linux.open"] = BridgeMethod(QuilPermission.LINUX) { ctx, p ->
            val sid = ctx.streams.newId("lnx")
            ctx.streams.registerOrClose(sid, Closeable { }, QuilPermission.LINUX)
            val memory = p.optInt("memoryMb", 0)
            val info = describe(ctx)
            if (memory > 0) info.put("memoryMb", memory.coerceIn(MIN_MEMORY_MB, MAX_MEMORY_MB))
            ctx.audit("linux", "máquina virtual iniciada (${info.getInt("memoryMb")} MB)")
            info.put("sid", sid)
        }
    }
}
