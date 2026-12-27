package com.santiovox.quilproduction.data

import java.io.File

/**
 * Espaço livre no lugar onde este arquivo está ou vai ficar. `File.usableSpace` devolve 0 para um caminho que não existe:
 * usado direto numa pasta ainda não criada (ou apagada no meio), vira "sem espaço" com o aparelho vazio (E75).
 */
val File.freeBytes: Long
    get() {
        var f: File? = absoluteFile
        while (f != null && !f.exists()) f = f.parentFile
        return f?.usableSpace ?: 0L
    }
