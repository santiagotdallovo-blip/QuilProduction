package com.santiovox.quilproduction

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.runtime.SystemPicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

/** Aparelho sem seletor de arquivos (Android TV): o arquivo chega pelo navegador de outro aparelho; salvar vai para Downloads. */
@RunWith(AndroidJUnit4::class)
class ReceiveFilesTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val tv = c.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

    private fun send(port: Int, code: String, id: String, name: String, data: ByteArray): Int =
        (URL("http://127.0.0.1:$port/$code/parte?id=$id&de=0&total=${data.size}&nome=$name").openConnection() as HttpURLConnection).run {
            requestMethod = "POST"; doOutput = true; setFixedLengthStreamingMode(data.size); outputStream.use { it.write(data) }; responseCode.also { disconnect() }
        }

    @Test
    fun onlyTheTvReplacesTheSystemPicker() {
        val open = SystemPicker.OpenMany().createIntent(c, arrayOf("*/*")); val save = SystemPicker.Save("text/plain").createIntent(c, "a.txt")
        val ours = ReceiveFilesActivity::class.java.name
        assertEquals(if (tv) ours else null, open.component?.className); assertEquals(if (tv) ours else null, save.component?.className)
        assertEquals(!tv, SystemPicker.canPickFolder(c))
    }

    @Test
    fun aFileSentByTheBrowserComesBackAsThePickerWouldReturnIt() {
        ActivityScenario.launchActivityForResult<ReceiveFilesActivity>(Intent(c, ReceiveFilesActivity::class.java)).use { s ->
            var port = 0; var code = ""
            s.onActivity { port = it.inbox!!.port; code = it.inbox!!.code }
            assertEquals(200, send(port, code, "abcdef0123", "ola.html", "<h1>Olá</h1>".toByteArray()))
            val r = s.result
            assertEquals(Activity.RESULT_OK, r.resultCode)
            val uri = ActivityResultContracts.OpenMultipleDocuments().parseResult(r.resultCode, r.resultData).single()
            assertEquals("<h1>Olá</h1>", c.contentResolver.openInputStream(uri)!!.use { String(it.readBytes()) })
            assertTrue(uri.lastPathSegment!!.endsWith("ola.html"))
        }
    }

    @Test
    fun savingWithoutAPickerWritesInDownloads() {
        val i = Intent(c, ReceiveFilesActivity::class.java).setAction(ReceiveFilesActivity.ACTION_SAVE).setType("text/plain").putExtra(Intent.EXTRA_TITLE, "quil-teste.txt")
        ActivityScenario.launchActivityForResult<ReceiveFilesActivity>(i).use { s ->
            val uri = s.result.resultData.data!!
            c.contentResolver.openOutputStream(uri, "wt")!!.use { it.write("salvo".toByteArray()) }
            assertEquals("salvo", c.contentResolver.openInputStream(uri)!!.use { String(it.readBytes()) })
            assertEquals(1, c.contentResolver.delete(uri, null, null))
        }
    }
}
