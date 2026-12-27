package com.santiovox.quilproduction.runtime

import android.content.Context

/**
 * O Quil está usando bibliotecas de OUTRA arquitetura por um tradutor (ex.: as ARM64 num processador x86_64, quando
 * alguém força a instalação com `--abi arm64-v8a`, ou num Chromebook)? O APK universal leva as quatro arquiteturas,
 * então num aparelho comum isso não acontece.
 *
 * Medido no emulador (tradutor Berberis, Android 17): o processo ARM64 vê um /proc/cpuinfo com 2 processadores e um
 * /sys com 6; o ONNX Runtime 1.32.0 (biblioteca original da Microsoft) derruba o processo ao ser carregado, até num
 * `dlopen` fora do Quil. Ver docs/V45-LIMITES-MEDIDOS.md.
 */
object NativeBridge {
    private fun family(abi: String): String = when {
        abi.startsWith("arm") -> "arm"
        abi.startsWith("x86") || abi == "i686" || abi == "amd64" -> "x86"
        else -> abi
    }

    /** Arquitetura das bibliotecas instaladas (o nome da pasta: arm64, arm, x86_64, x86). */
    fun libraryAbi(context: Context): String = context.applicationInfo.nativeLibraryDir.substringAfterLast('/')

    /** Arquitetura em que a máquina virtual do Android roda de verdade. */
    fun processAbi(): String = System.getProperty("os.arch").orEmpty()

    fun translated(context: Context): Boolean = family(libraryAbi(context)) != family(processAbi())
}
