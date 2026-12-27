package com.santiovox.quilproduction.runtime

import android.content.Context
import java.io.File

/**
 * O shell dos processos isolados. O Android 14 tirou deles o direito de abrir o `/system/bin/sh` e o toybox (os comandos `ls`, `cat`,
 * `grep`…); o 12, o 13, o 15 e o 17 permitem. Onde o sistema nega, o Quil usa os mesmos dois programas, compilados do código do
 * Android (`native/shell`), que vêm no APK. Chame de DENTRO do processo isolado: é a regra dele que vale.
 */
internal object OwnShell {
    private const val SYSTEM = "/system/bin/sh"

    /** Onde procurar comandos. A pasta xbin quase sempre é fechada aos apps, e procurar nela troca «não existe» por «sem permissão». */
    fun searchPath(): String = if (File("/system/xbin").canExecute()) "/system/bin:/system/xbin" else "/system/bin"

    fun denied(): Boolean = !File(SYSTEM).canExecute()

    private fun lib(c: Context, name: String) = File(c.applicationInfo.nativeLibraryDir, name).takeIf { it.isFile }?.path

    fun path(c: Context): String = if (denied()) lib(c, "libquilsh.so") ?: SYSTEM else SYSTEM

    /** Gancho para Node ([musl]) e Python: quem abre um programa do sistema negado recebe o do Quil. Null = não precisa. */
    fun hook(c: Context, musl: Boolean): String? = if (denied()) lib(c, if (musl) "libnexec.so" else "libquilexec.so") else null
}
