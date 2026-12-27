package com.santiovox.quilproduction

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.QuilNotificationListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Central de controle, notificações de outros apps, uso dos apps e acessos especiais (4.5.0). Os acessos especiais são
 * ligados pelo shell do adb (o mesmo efeito de o usuário ligar nas Configurações) e desligados no fim.
 */
@RunWith(AndroidJUnit4::class)
class ControlCenterTest {
    private val quil = QuilHarness()
    private val pkg = quil.context.packageName
    private val listener = QuilNotificationListener.component(quil.context).flattenToString()

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = quil.instrumentation.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    @After
    fun tearDown() {
        shell("appops set $pkg WRITE_SETTINGS default")
        shell("appops set $pkg GET_USAGE_STATS default")
        shell("cmd notification disallow_dnd $pkg")
        shell("cmd notification disallow_listener $listener")
        shell("cmd notification cancel quilteste")
        quil.cleanUp()
    }

    @Test
    fun controlCenterNotificationsUsageAndAccesses() {
        val app = quil.install("Central", listOf("controlcenter", "notifications.read", "apps.usage"))
        val s = quil.open(app)
        // sem os acessos: estado legível e a recusa com o id do acesso
        val before = s.obj(
            "const a = await Quil.access.status(); const st = await Quil.controlCenter.status(); let b = null; " +
                "try { await Quil.controlCenter.brightness(0.5); b = 'mudou'; } catch (e) { b = e.code + ':' + e.permission; } " +
                "const v = await Quil.controlCenter.volume({ stream: 'music', value: 3 }); " +
                "return { ids: a.map(x => x.id).join(), canChange: st.brightness.canChange, b, v: v.value, max: st.volume.music.max, torch: st.torch.available };",
        )
        assertEquals("allFiles,overlay,notificationListener,usageStats,writeSettings,dnd,battery,exactAlarm,deviceAdmin,accessibilityLock,touchService", before.getString("ids"))
        assertEquals(false, before.getBoolean("canChange"))
        assertEquals("android_special_permission_needed:writeSettings", before.getString("b"))
        assertEquals(minOf(3, before.getInt("max")), before.getInt("v"))
        // a tela "Alterar configurações do sistema" que o Quil abriu: volta ao app
        Thread.sleep(2_000)
        var focused = true
        quil.instrumentation.runOnMainSync { focused = s.activity.hasWindowFocus() }
        if (!focused) runCatching { shell("input keyevent KEYCODE_BACK") }
        quil.waitFor(10_000, "volta ao app") { var f = false; quil.instrumentation.runOnMainSync { f = s.activity.hasWindowFocus() }; f }

        // com os acessos ligados (como o usuário faria nas Configurações)
        shell("appops set $pkg WRITE_SETTINGS allow")
        shell("cmd notification allow_dnd $pkg")
        shell("appops set $pkg GET_USAGE_STATS allow")
        shell("cmd notification allow_listener $listener")
        quil.waitFor(15_000, "acesso a notificações conectado") { QuilNotificationListener.instance != null }
        shell("cmd notification post -t QuilTituloTeste quilteste QuilTextoTeste") // executeShellCommand não interpreta aspas
        val after = s.obj(
            "await Quil.controlCenter.brightness(0.5); const st = await Quil.controlCenter.status(); " +
                "await Quil.controlCenter.dnd('priority'); const d1 = (await Quil.controlCenter.status()).dnd.mode; " +
                "await Quil.controlCenter.dnd('all'); const d2 = (await Quil.controlCenter.status()).dnd.mode; " +
                "let lista = []; for (let i = 0; i < 40; i++) { lista = await Quil.notificationListener.list(); " +
                "if (lista.some(n => n.title === 'QuilTituloTeste')) break; await new Promise(r => setTimeout(r, 250)); } " +
                "const n = lista.find(n => n.title === 'QuilTituloTeste'); const midia = await Quil.controlCenter.media.list(); " +
                "const uso = await Quil.launcher.usage({ days: 1 }); const proprio = lista.some(x => x.package === Quil.app.id); " +
                "return { brilho: st.brightness.value, manual: !st.brightness.auto, d1, d2, achou: !!n, texto: n && n.text, pacote: n && n.package, " +
                "midia: Array.isArray(midia), uso: Array.isArray(uso), quilNaLista: lista.some(x => x.package.indexOf('com.santiovox.quilproduction') === 0) };",
            60_000,
        )
        assertEquals(0.5, after.getDouble("brilho"), 0.01)
        assertTrue(after.getBoolean("manual"))
        assertEquals("priority", after.getString("d1"))
        assertEquals("all", after.getString("d2"))
        if (android.os.Build.VERSION.SDK_INT >= 29) { // o `cmd notification post` do teste não existe no Android 8 e 9
            assertTrue(after.toString(), after.getBoolean("achou"))
            assertEquals("QuilTextoTeste", after.getString("texto"))
            assertEquals("com.android.shell", after.getString("pacote"))
        }
        assertTrue(after.getBoolean("midia") && after.getBoolean("uso"))
        assertEquals("notificações do próprio Quil nunca são entregues", false, after.getBoolean("quilNaLista"))
    }
}
