package com.santiovox.quilproduction

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.HomeApp
import com.santiovox.quilproduction.runtime.TileStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Tela inicial (HOME), apps instalados, papel de parede, tela de bloqueio e blocos rápidos. */
@RunWith(AndroidJUnit4::class)
class LauncherTest {
    private val quil = QuilHarness()
    private val ctx get() = quil.context
    private val home get() = ComponentName(ctx, HomeActivity::class.java)

    @After
    fun tearDown() {
        quil.cleanUp()
        HomeApp.set(ctx, null)
    }

    /** Gerenciador de telas iniciais (4.5.0): histórico, lista do Quil e recuperação depois de falhas seguidas. */
    @Test
    fun homeManagerKeepsHistoryAndRecoversFromFailures() {
        val a = quil.install("Launcher A", listOf("launcher"))
        val b = quil.install("Launcher B", listOf("launcher"))
        HomeApp.set(ctx, a.id)
        HomeApp.set(ctx, HomeApp.QUIL_LIST)
        assertNull("a lista do Quil não abre app nenhum", HomeApp.effective(ctx))
        HomeApp.set(ctx, b.id)
        // as 3 escolhas mais recentes, na ordem (o histórico é do aparelho: pode ter entradas antigas depois delas)
        assertEquals(listOf(b.id, HomeApp.QUIL_LIST, a.id), HomeApp.history(ctx).take(3).map { it.getString("appId") })
        assertEquals(b.id, HomeApp.effective(ctx))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, ctx.packageManager.getComponentEnabledSetting(home))

        // duas falhas e um carregamento bom: nada muda; três falhas seguidas na janela: recuperação
        val t = System.currentTimeMillis()
        assertFalse(HomeApp.failed(ctx, b.id, t))
        assertFalse(HomeApp.failed(ctx, b.id, t + 1_000))
        HomeApp.loaded(ctx, b.id)
        assertFalse(HomeApp.failed(ctx, b.id, t + 2_000))
        assertFalse(HomeApp.failed(ctx, b.id, t + 3_000))
        // falha antiga (fora da janela) não conta
        assertFalse(HomeApp.failed(ctx, b.id, t + 3_000 + HomeApp.FAILURE_WINDOW_MS + 10))
        assertFalse(HomeApp.failed(ctx, b.id, t + 3_000 + HomeApp.FAILURE_WINDOW_MS + 20))
        assertTrue(HomeApp.failed(ctx, b.id, t + 3_000 + HomeApp.FAILURE_WINDOW_MS + 30))
        assertEquals(b.id, HomeApp.recovery(ctx))
        assertNull("em recuperação o Início abre a lista do Quil", HomeApp.effective(ctx))
        val s = quil.open(b)
        val st = s.obj("return await Quil.launcher.status();")
        assertTrue(st.getBoolean("chosen") && st.getBoolean("recovery") && !st.getBoolean("isHome"))
        s.close()

        // escolher de novo sai da recuperação; remover o app tira do histórico e da escolha
        HomeApp.set(ctx, b.id)
        assertNull(HomeApp.recovery(ctx))
        assertEquals(b.id, HomeApp.effective(ctx))
        HomeApp.forget(ctx, b.id)
        assertNull(HomeApp.get(ctx))
        assertTrue(HomeApp.history(ctx).none { it.getString("appId") == b.id })
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, ctx.packageManager.getComponentEnabledSetting(home))
    }

    @Test
    fun installedAppsNeedThePermissionAndOnlyLauncherEntriesOpen() {
        val negado = quil.install("LauncherSem", listOf("launcher"), granted = emptyList())
        quil.set(negado, QuilPermission.LAUNCHER, PermState.DENY)
        val sem = quil.open(negado).obj("let e = ''; try { await Quil.launcher.apps(); } catch (x) { e = x.code; } return { e, st: await Quil.launcher.status() };")
        assertEquals("permission_denied", sem.getString("e"))
        assertFalse(sem.getJSONObject("st").getBoolean("chosen"))

        val r = quil.open(quil.install("LauncherCom", listOf("launcher"))).obj(
            "const apps = await Quil.launcher.apps({ icons: true, size: 48 }); " +
                "let falso = ''; try { await Quil.launcher.launch('com.exemplo.nao.existe'); } catch (x) { falso = x.code; } " +
                "let interna = ''; try { await Quil.launcher.launch('${ctx.packageName}', 'com.santiovox.quilproduction.RunnerActivity'); } catch (x) { interna = x.code; } " +
                "const eu = apps.find(a => a.package === '${ctx.packageName}'); " +
                "return { n: apps.length, eu: !!eu, icone: eu && eu.icon ? eu.icon.slice(0, 22) : null, falso, interna };",
        )
        // as entradas de celular e as de TV que o Android mostra ao Quil (na TV quase todos os apps só têm a da TV)
        val pm = ctx.packageManager
        val esperado = (pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0) +
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0))
            .map { it.activityInfo.packageName + "/" + it.activityInfo.name }.toSet().size
        assertEquals(r.toString(), esperado, r.getInt("n"))
        assertTrue(r.toString(), r.getInt("n") >= 2 && r.getBoolean("eu"))
        // na TV: um app que só tem a entrada da TV aparece marcado e abre
        val soTv = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)
            .map { it.activityInfo }.firstOrNull { a ->
                a.packageName != ctx.packageName && pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(a.packageName, a.name), 0).isEmpty()
            }
        if (soTv != null) {
            val s2 = quil.open(quil.install("LauncherTv", listOf("launcher")))
            val tv = s2.obj("const a = (await Quil.launcher.apps()).find(x => x.package === '${soTv.packageName}' && x.activity === '${soTv.name}'); " +
                "if (a) await Quil.launcher.launch(a.package, a.activity); return { achou: !!a, tv: a ? a.tv : null };")
            assertTrue(tv.toString(), tv.getBoolean("achou") && tv.getBoolean("tv"))
            quil.waitFor(15_000, "app de TV aberto: ${soTv.packageName}") {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand("dumpsys activity activities"))
                    .use { String(it.readBytes()) }.lines().firstOrNull { "topResumedActivity" in it || "mResumedActivity" in it }?.contains(soTv.packageName) == true
            }
            android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK")).use { it.readBytes() }
        }
        assertEquals("data:image/png;base64,", r.getString("icone"))
        assertEquals("not_found", r.getString("falso"))
        // uma tela interna (não exportada) do Quil não está na gaveta: não abre por aqui
        assertEquals("not_found", r.getString("interna"))
    }

    @Test
    fun aQuilAppBecomesTheHomeScreenOnlyAfterConfirmationAndCanLeave() {
        assertTrue("a tela inicial do Quil começa desligada", ctx.packageManager.getComponentEnabledSetting(home) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        val app = quil.install("MinhaTelaInicial", listOf("launcher"))
        val s = quil.open(app)
        s.start("recusa", "try { await Quil.launcher.setAsHome(); return 'virou'; } catch (e) { return e.code; }")
        s.answerConfirm(false)
        assertEquals("cancelled", s.result("recusa"))
        assertNull(HomeApp.get(ctx))

        // Na TV o diálogo de escolha do Android não aceita teclas injetadas enquanto o teste espera (medido: Voltar, OK e
        // setas, de dentro e de fora do teste). Lá o teste cobre o outro caminho real: o Quil já é a tela inicial (dado
        // pelo shell, como se o usuário tivesse escolhido antes) e setAsHome não mostra diálogo. No celular, o diálogo.
        val naTv = ctx.getSystemService(android.app.UiModeManager::class.java)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        val antes = android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand("cmd role get-role-holders --user 0 android.app.role.HOME"))
            .use { String(it.readBytes()) }.trim()
        fun sh(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand(c)).use { it.readBytes() }
        if (naTv) {
            // a tela inicial do Quil precisa estar ligada para o Android aceitá-la no papel (setAsHome a liga do mesmo jeito)
            ctx.packageManager.setComponentEnabledSetting(home, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            sh("cmd role add-role-holder --user 0 android.app.role.HOME ${ctx.packageName}")
        }
        try {
            s.start("aceita", "return await Quil.launcher.setAsHome();")
            assertTrue(s.answerConfirm(true).contains("tela inicial"))
            // o Android mostra a escolha do launcher; o teste a fecha com Voltar (o usuário pode escolher outro)
            quil.waitFor(15_000, "tela inicial ligada") { HomeApp.get(ctx) == app.id }
            // Fecha a escolha do Android com Voltar só quando ELA tem o foco (o foco também sai da tela enquanto o diálogo de
            // confirmação do Quil fecha; na TV a escolha demora a aparecer). Um Voltar a mais fecharia o próprio app.
            fun focus() = android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand("dumpsys window"))
                .use { String(it.readBytes()) }.lines().lastOrNull { "mCurrentFocus" in it }.orEmpty() // o relatório começa pelo último travamento, com o foco daquela hora
            val ate = android.os.SystemClock.elapsedRealtime() + 15_000
            var dialogo = false
            while (!dialogo && android.os.SystemClock.elapsedRealtime() < ate) {
                Thread.sleep(300)
                dialogo = focus().let { "RequestRoleActivity" in it || "permissioncontroller" in it || "HomeSettings" in it }
            }
            android.util.Log.i("LauncherTest", "diálogo do Android com o foco: $dialogo (${focus().trim()}); tela inicial ${HomeApp.get(ctx)}")
            // a TV ainda monta o diálogo quando ele pega o foco e descarta a tecla: espera, manda Voltar e confere (até 3 vezes)
            var tentativas = 0
            while (dialogo && tentativas < 3) {
                Thread.sleep(1_500)
                // na TV o diálogo ignora Voltar (medido no Android TV 16): o usuário confirma o botão em foco, "Cancelar", com o OK
                val tela = ctx.getSystemService(android.app.UiModeManager::class.java)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
                val tecla = if (tela) "KEYCODE_DPAD_CENTER" else "KEYCODE_BACK"
                android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand("input keyevent $tecla")).use { it.readBytes() }
                tentativas++
                Thread.sleep(700)
                dialogo = focus().let { "RequestRoleActivity" in it || "HomeSettings" in it }
                android.util.Log.i("LauncherTest", "Voltar $tentativas: foco agora ${focus().trim()}")
            }
            val r = s.result("aceita", 30_000) as org.json.JSONObject
            assertTrue(r.toString(), r.getBoolean("chosen"))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, ctx.packageManager.getComponentEnabledSetting(home))

            // a HomeActivity mostra o app escolhido
            val h = quil.instrumentation.startActivitySync(Intent(ctx, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as HomeActivity
            quil.waitFor(30_000, "app na tela inicial") {
                var p: com.santiovox.quilproduction.runtime.PageSession? = null; quil.instrumentation.runOnMainSync { p = h.page }
                p?.let { runCatching { quil.Session(h, it).read("location.host") }.getOrNull()?.contains(app.id) } == true
            }
            quil.instrumentation.runOnMainSync { h.finish() }

            assertTrue(s.js("return await Quil.launcher.clearHome();") as Boolean)
            assertNull(HomeApp.get(ctx))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, ctx.packageManager.getComponentEnabledSetting(home))
        } finally {
            if (naTv && antes.isNotBlank()) sh("cmd role add-role-holder --user 0 android.app.role.HOME ${antes.lines().first().trim()}")
        }
    }

    @Test
    fun wallpaperTilesAndLockScreen() {
        val app = quil.install("Painel", listOf("wallpaper", "tiles", "lockscreen"))
        val s = quil.open(app)
        val r = s.obj(
            "const c = document.createElement('canvas'); c.width = 64; c.height = 64; const g = c.getContext('2d'); g.fillStyle = '#3d5afe'; g.fillRect(0, 0, 64, 64); " +
                "const info = await Quil.wallpaper.info(); " +
                "const fundo = await Quil.wallpaper.set(c.toDataURL('image/png'), { target: 'home' }); " +
                "let ruim = ''; try { await Quil.wallpaper.set('data:image/png;base64,AAAA'); } catch (e) { ruim = e.code; } " +
                "const t = await Quil.tiles.set({ label: 'Luz da sala', action: 'alternar', subtitle: 'desligada' }); " +
                "const lista = await Quil.tiles.list(); " +
                "const bloqueio = await Quil.lockscreen.show(true); const st = await Quil.lockscreen.status(); await Quil.lockscreen.show(false); " +
                "return { info, fundo: fundo.target, ruim, slot: t.slot, lista, bloqueio: bloqueio.on, st };",
        )
        assertTrue(r.toString(), r.getJSONObject("info").getBoolean("supported"))
        assertEquals("home", r.getString("fundo"))
        assertEquals("bad_data", r.getString("ruim"))
        val slot = r.getInt("slot")
        assertEquals(app.id, TileStore.get(ctx, slot)!!.getString("appId"))
        assertEquals("Luz da sala", r.getJSONObject("lista").getJSONArray("tiles").getJSONObject(0).getString("label"))
        assertTrue(r.getBoolean("bloqueio"))
        assertFalse(r.getJSONObject("st").getBoolean("replaceable"))

        // outro app não toma o bloco nem o vê
        val outro = quil.open(quil.install("Intruso", listOf("tiles"))).obj(
            "let e = ''; try { await Quil.tiles.set({ slot: $slot, label: 'meu' }); } catch (x) { e = x.code; } return { e, n: (await Quil.tiles.list()).tiles.length };",
        )
        assertEquals("busy", outro.getString("e"))
        assertEquals(0, outro.getInt("n"))
        // remover o app libera o bloco
        quil.cleanUp()
        assertNull(TileStore.get(ctx, slot))
    }
}
