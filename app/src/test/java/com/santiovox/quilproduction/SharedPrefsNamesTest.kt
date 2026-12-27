package com.santiovox.quilproduction

import com.santiovox.quilproduction.backup.EcosystemBackup
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * O backup força a gravação dos SharedPreferences antes de exportar (EcosystemBackup.flushPreferences), inclusive dos que
 * acabaram de nascer com apply() e ainda não têm arquivo. Para isso a lista de nomes conhecidos tem de cobrir todo o código.
 */
class SharedPrefsNamesTest {
    @Test
    fun theBackupKnowsEverySharedPreferencesNameTheCodeUses() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val names = HashSet<String>()
        val direct = Regex("""getSharedPreferences\(\s*"([^"]+)"""")
        val constant = Regex("""\bPREFS(?:_NAME)?\s*=\s*"([^"]+)"""")
        root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.forEach { f ->
            val t = f.readText()
            direct.findAll(t).forEach { names += it.groupValues[1] }
            constant.findAll(t).forEach { names += it.groupValues[1] }
        }
        assertTrue("achou nomes no código: $names", names.size >= 10)
        val missing = names - EcosystemBackup.KNOWN_PREFERENCES.toSet()
        assertTrue("faltam em EcosystemBackup.KNOWN_PREFERENCES: $missing", missing.isEmpty())
    }
}
