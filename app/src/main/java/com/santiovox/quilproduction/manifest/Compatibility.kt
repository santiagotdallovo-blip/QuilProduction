package com.santiovox.quilproduction.manifest

import com.santiovox.quilproduction.runtime.BuiltinRuntimes

/** Requisitos declarados no manifesto (campo `requires`) — o que precisa existir para o app funcionar. */
class Requirements(
    val android: Int = 0,
    val abis: List<String> = emptyList(),
    val features: List<String> = emptyList(),
    val memoryMb: Int = 0,
    val storageMb: Int = 0,
)

/** O que o aparelho oferece, para conferir na importação. */
class DeviceEnv(
    val sdk: String,
    val androidSdk: Int,
    val abis: List<String>,
    val features: Set<String>,
    val memoryMb: Int,
    val freeStorageMb: Long,
)

class CompatibilityReport(val blockers: List<String>, val warnings: List<String>)

/** Confere o manifesto contra o aparelho. `requires` bloqueia a instalação; `optional` só avisa. Puro e testável. */
object Compatibility {
    /** Nomes aceitos em requires.features / optional. */
    val FEATURES = linkedMapOf(
        "bluetooth" to "Bluetooth", "bluetoothLe" to "Bluetooth LE", "usbHost" to "USB host (OTG)", "nfc" to "NFC", "midi" to "MIDI",
        "camera" to "câmera", "flash" to "flash", "microphone" to "microfone", "gps" to "GPS", "telephony" to "telefonia",
        "fingerprint" to "digital", "ar" to "ARCore", "vulkan" to "Vulkan", "termux" to "Linux nativo",
    )

    /** Compara versões "3.0.0"; partes ausentes valem 0. */
    fun compareVersions(a: String, b: String): Int {
        val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    fun check(manifest: QuilManifest, env: DeviceEnv): CompatibilityReport {
        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        if (manifest.minQuil.isNotEmpty() && compareVersions(manifest.minQuil, env.sdk) > 0) {
            blockers += "Precisa do Quil ${manifest.minQuil} ou mais novo (este é o ${env.sdk})."
        }
        val r = manifest.requires
        if (r.android > env.androidSdk) blockers += "Precisa do Android com API ${r.android} (este aparelho é API ${env.androidSdk})."
        if (r.abis.isNotEmpty() && r.abis.none { it in env.abis }) {
            blockers += "Precisa de processador ${r.abis.joinToString("/")} (este é ${env.abis.joinToString("/")})."
        }
        r.features.filter { it !in env.features }.forEach {
            val name = FEATURES[it] ?: it
            if (it == "termux") warnings += "Pede o Linux nativo, que não veio para este processador: o Quil usa a máquina virtual no lugar (mais lenta)."
            else blockers += "Precisa de $name, que este aparelho não tem."
        }
        if (r.memoryMb > 0 && env.memoryMb < r.memoryMb) warnings += "Recomenda ${r.memoryMb} MB de memória (o aparelho tem ${env.memoryMb} MB)."
        if (r.storageMb > 0 && env.freeStorageMb < r.storageMb) warnings += "Recomenda ${r.storageMb} MB livres (há ${env.freeStorageMb} MB)."
        manifest.optionalFeatures.filter { it !in env.features }.forEach {
            warnings += "Opcional ausente neste aparelho: ${FEATURES[it] ?: it}."
        }
        manifest.runtimes.forEach { declared ->
            val (name, wanted) = BuiltinRuntimes.parse(declared)
            val info = BuiltinRuntimes.all[name] ?: return@forEach // outros (python, node) são informativos: vêm do Termux
            if (!BuiltinRuntimes.satisfies(info, wanted)) blockers += "Pede $name $wanted; este Quil traz $name ${info.version}."
        }
        return CompatibilityReport(blockers, warnings)
    }
}
