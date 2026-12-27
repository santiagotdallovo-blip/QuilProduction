package com.santiovox.quilproduction.runtime

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Modo de código confiável (V5, seção 09).
 *
 * O Linux nativo do Quil (proot próprio + Alpine, [TermuxInternal]) roda com a identidade do próprio Quil: o proot
 * NÃO é uma fronteira de segurança. Onde o kernel permite, a barreira por app ([NativeWall]) é; nos outros aparelhos, não
 * há nenhuma. Por isso ele só existe com este modo ligado:
 * - desligado por padrão, inclusive para quem atualiza de uma versão anterior;
 * - só o usuário liga, na tela Ajustes ([com.santiovox.quilproduction.ui.SettingsScreen]); não há método da ponte que o
 *   ligue (nem para os apps nem para o agente);
 * - enquanto ligado, a tela inicial do Quil mostra um aviso permanente, e cada programa em execução aparece em
 *   Processos e Execução;
 * - além do modo ligado, cada app precisa da permissão `termux` em Permitir e da confirmação do risco
 *   ([TermuxInternal.ensureAllowed]); o usuário pode exigir a confirmação a cada execução ([everyRun]).
 *
 * Com o modo desligado, quem pede o Linux cai nos motores isolados: a máquina virtual (v86, dentro do processo
 * isolado do WebView) e os motores nativos de Python e Node em `isolatedProcess`.
 */
object TrustedMode {
    private const val PREFS = "trusted_mode"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SINCE = "since"

    private val state = MutableStateFlow<Boolean?>(null)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(c: Context): Boolean {
        state.value?.let { return it }
        return prefs(c).getBoolean(KEY_ENABLED, false).also { state.value = it }
    }

    /** Para a interface: começa com o valor salvo. */
    fun flow(c: Context): StateFlow<Boolean?> {
        enabled(c)
        return state.asStateFlow()
    }

    fun since(c: Context): Long = prefs(c).getLong(KEY_SINCE, 0)

    /**
     * Só a tela Ajustes chama isto, depois de o usuário confirmar o aviso. Desligar encerra na hora todos os programas
     * do Linux nativo de todos os apps.
     */
    fun setEnabledByUser(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(KEY_ENABLED, on).putLong(KEY_SINCE, if (on) System.currentTimeMillis() else 0).commit()
        state.value = on
        if (!on) ProcessRegistry.list(null).filter { it.kind == TermuxInternal.KIND }.forEach { runCatching { it.kill() } }
    }

    fun everyRun(c: Context, appId: String): Boolean = prefs(c).getBoolean("every:$appId", false)

    fun setEveryRun(c: Context, appId: String, on: Boolean) {
        prefs(c).edit().putBoolean("every:$appId", on).apply()
    }

    fun describe(c: Context): org.json.JSONObject = org.json.JSONObject()
        .put("enabled", enabled(c))
        .put("since", since(c).takeIf { it > 0 } ?: org.json.JSONObject.NULL)
}
