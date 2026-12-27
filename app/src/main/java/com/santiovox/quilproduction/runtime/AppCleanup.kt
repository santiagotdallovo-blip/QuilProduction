package com.santiovox.quilproduction.runtime

import android.content.Context

/**
 * O que existe FORA da pasta do app e precisa sumir quando ele é removido (a pasta, com dados, bancos e registro, é
 * apagada pelo repositório; os dados web, pelo [WebDataCleaner]). Cada recurso novo que viver fora da pasta entra aqui.
 *
 * Cada etapa é independente: uma que falhe não pode impedir as seguintes (antes, uma exceção no começo deixava o app no
 * histórico de telas iniciais, nos blocos rápidos e no papel de parede animado).
 */
object AppCleanup {
    fun onRemove(context: Context, appId: String) {
        val steps: List<() -> Unit> = listOf(
            { context.container.keeper.releaseApp(appId) },
            { TermuxInternal.removeApp(context, appId) }, // processos, confirmação e a árvore files/termux/apps/<id>
            { AppKeys.deleteAll(appId) },
            { Isolation.forget(context, appId) }, // modo estrito: apaga os dados web do app no processo selado
            { SecretVault.forget(appId) },
            { com.santiovox.quilproduction.accounts.OAuthGateway.forgetApp(context, appId) }, // contas autorizadas para o app
            { com.santiovox.quilproduction.accounts.QuilProfiles.forgetApp(context, appId) }, // sessão do perfil neste app
            { Scheduler.removeApp(context, appId) },
            { ScheduleLog.forgetApp(context, appId) },
            { DeviceTier.forget(context, appId) },
            { com.santiovox.quilproduction.perf.PerfProfiles.forget(context, appId) }, // perfil de desempenho e medições
            { com.santiovox.quilproduction.pad.PadProfiles.forget(context, appId) }, // teclas e controles na tela
            { ShareInbox.forget(context, appId) },
            { ScreenRecordService.stopForApp(appId, "removed") },
            { VpnController.downAsync(context, appId) },
            { WidgetStore.clearApp(context, appId, unbind = true) },
            { LaunchActions.forget(appId) },
            { context.container.notifier.forget(appId) }, // notificações, canais do app no Android, ids e ações pendentes
            { context.container.diagnostics.deleteApp(appId) },
            { context.container.limitations.deleteApp(appId) }, // relatórios e ocorrências de limitações vindos deste app
            { HomeApp.forget(context, appId) },
            { Continuity.forget(context, appId) }, // marcas e sessão da continuidade entre aparelhos
            { Morph.forget(context, appId) }, // era a interface do Quil: a original volta
            { WebEngines.forget(context, appId) }, // motor da página
            { com.santiovox.quilproduction.window.WindowPrefs(context).forget(appId) }, // tela cheia e zoom escolhidos para o app
            { TileStore.clearApp(context, appId) },
            { OverlayController.closeApp(context, appId) }, // elementos sobre outros apps
            { TouchRunner.stopApp(appId, "removed") },
            { ServerPorts.forget(context, appId) }, // portas lembradas dos servidores locais
            { AppWidgetHosting.removeApp(context, appId) }, // host de widgets de outros apps (e os vínculos)
            { LiveShader.forgetApp(context, appId) }, // o papel de parede animado volta ao desenho padrão
            { context.container.nexus.forgetApp(appId) }, // Nexus: escolhas, desligados e o histórico como chamador; chamadas em andamento do app
        )
        for (step in steps) runCatching(step)
        // chaves de servidores SSH conhecidas ficam na pasta do app (apagada pelo repositório); as chaves privadas, no cofre
    }

    private val Context.container get() = (applicationContext as com.santiovox.quilproduction.QuilApp).container
}
