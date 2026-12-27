package com.santiovox.quilproduction

import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.LinuxModule
import com.santiovox.quilproduction.ui.Licenses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AboutAndLinuxTest {
    private val assets = File("src/main/assets")

    @Test
    fun licenseInventoryListsEveryBundledPieceWithItsText() {
        val sections = Licenses.parse(File(assets, "licencas/inventario.json").readText())
        assertEquals(7, sections.size)
        for (section in sections) assertTrue(section.title, section.items.isNotEmpty())
        for (item in sections.flatMap { it.items }) {
            item.text?.let { assertTrue("falta o texto $it", File(assets, "licencas/$it").length() > 500) }
        }
        // 4.8.0: nenhuma peça fica com a licença "por conferir" (os POMs que o cache do Gradle não tem vêm de tools/pom_verificados.json)
        val porConferir = sections.flatMap { it.items }.filter { "conferir" in it.detail }.map { it.title }
        assertTrue("licença por conferir: $porConferir", porConferir.isEmpty())
        // 4.13.0: a máquina virtual, o Linux do Quil e o Node vêm da Alpine; cada pacote aponta para a receita que o compilou
        fun packages(title: String) = sections.single { it.title.contains(title, ignoreCase = true) }.items
        val linux = packages("máquina virtual")
        for ((title, least) in listOf("máquina virtual" to 50, "Linux do Quil" to 80, "Node nativo" to 10)) packages(title).let { list ->
            assertTrue("$title: ${list.size}", list.size > least)
            assertTrue("todo pacote ($title) precisa do endereço do código-fonte", list.all { it.url?.startsWith("https://") == true })
        }
        assertTrue(linux.any { it.title == "linux-virt" } && linux.any { it.title == "python3" })
    }

    @Test
    fun nativeLinuxOnlyWithTrustedModeAndNeverTheTermuxApp() {
        val linux = QuilPermission.LINUX.id
        val termux = QuilPermission.TERMUX.id
        // V5: modo de código confiável desligado (padrão) -> sempre a máquina virtual isolada
        assertEquals("quil" to false, LinuxModule.choose(setOf(linux), nativeTrusted = false))
        assertEquals("quil" to true, LinuxModule.choose(setOf(termux), nativeTrusted = false))
        assertEquals("quil" to false, LinuxModule.choose(emptySet(), nativeTrusted = false))
        // ligado: só quem declara termux (e não linux) vai ao Linux nativo
        assertEquals("termux-internal" to false, LinuxModule.choose(setOf(termux), nativeTrusted = true))
        assertEquals("quil" to false, LinuxModule.choose(setOf(linux, termux), nativeTrusted = true))
        assertEquals("quil" to false, LinuxModule.choose(emptySet(), nativeTrusted = true))
    }

    @Test
    fun linuxImageIndexMatchesThePack() {
        val index = File(assets, "linux/base.json").readText()
        val image = LinuxModule.parseIndex(index)
        assertEquals(3L * 1024 * 1024 * 1024, image.diskBytes)
        val blocks = org.json.JSONObject(index).getJSONArray("blocos")
        var end = 0L
        for (i in 0 until blocks.length()) {
            val b = blocks.optJSONArray(i) ?: continue
            assertEquals("blocos fora de ordem", end, b.getLong(0))
            end = b.getLong(0) + b.getLong(1)
        }
        assertEquals(File(assets, "linux/base.pack").length(), end)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(File(assets, "linux/base.pack").readBytes())
        assertEquals(image.digest, digest.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun suggestedMemoryStaysInsideTheLimits() {
        assertEquals(128, LinuxModule.suggestedMemoryMb(1024L * 1024 * 1024))
        assertEquals(341, LinuxModule.suggestedMemoryMb(4096L * 1024 * 1024))
        assertEquals(384, LinuxModule.suggestedMemoryMb(16384L * 1024 * 1024))
    }
}
