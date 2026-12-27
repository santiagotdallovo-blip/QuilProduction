package com.santiovox.quilproduction.window

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Política de janela de um app (V5 itens 15 e 22): o que o AUTOR declara no manifesto, o que o USUÁRIO escolhe e o que de fato vale.
 *
 * Precedência (da mais forte para a mais fraca): saída do usuário nesta sessão > escolha do usuário por app > pedido do app em
 * tempo de execução (`Quil.screen.immersive`) > declaração do manifesto > padrão. O usuário sempre vence o app: é a regra de
 * acessibilidade e de "saída óbvia" do comando mestre.
 */
object WindowPolicy {
    const val DISPLAY_STANDARD = "standard"
    const val DISPLAY_IMMERSIVE = "immersive"
    const val ZOOM_FIXED = "fixed"
    const val ZOOM_PAGE = "page"

    /** Escolha do usuário para a tela cheia deste app. */
    enum class UserDisplay(val id: String, val label: String) {
        FOLLOW("", "Seguir o app"),
        ALWAYS("always", "Sempre em tela cheia"),
        NEVER("never", "Nunca em tela cheia");

        companion object { fun of(id: String?): UserDisplay = entries.firstOrNull { it.id == id } ?: FOLLOW }
    }

    /** Escolha do usuário para o zoom da página deste app. */
    enum class UserZoom(val id: String, val label: String) {
        FOLLOW("", "Seguir o app"),
        PAGE("page", "Zoom livre na página (acessibilidade)"),
        FIXED("fixed", "Escala fixa");

        companion object { fun of(id: String?): UserZoom = entries.firstOrNull { it.id == id } ?: FOLLOW }
    }

    /**
     * O ícone "Sair da tela cheia" no canto dos apps. É só a APARÊNCIA da saída: esconder o ícone não prende ninguém na tela cheia (a borda
     * traz as barras do Android, Voltar continua valendo e Detalhes → Janela desliga a tela cheia do app).
     */
    enum class ExitIcon(val id: String, val label: String) {
        SHOW("show", "Mostrar"),
        FADE("fade", "Some sozinho"),
        HIDE("hide", "Esconder");

        companion object { fun of(id: String?): ExitIcon? = entries.firstOrNull { it.id == id } }
    }

    /** Escolha deste app, senão a geral do Quil, senão some sozinho (com a tela cheia por padrão, um ícone fixo cobriria o canto de todos os apps). */
    fun exitIcon(app: ExitIcon?, general: ExitIcon?): ExitIcon = app ?: general ?: ExitIcon.FADE

    /**
     * O ícone está na tela agora? "Some sozinho" fica visível nos primeiros segundos e SEMPRE para quem depende dele: exploração por toque
     * (TalkBack), que precisa de algo para focar.
     */
    fun exitIconVisible(mode: ExitIcon, recentlyShown: Boolean, touchExploration: Boolean): Boolean = when (mode) {
        ExitIcon.SHOW -> true
        ExitIcon.HIDE -> false
        ExitIcon.FADE -> recentlyShown || touchExploration
    }

    /** Resultado: o que vale agora e de onde veio (`user`, `app`, `manifest`, `default`). */
    class Effective(val on: Boolean, val source: String)

    /** [byDefault]: como abrem os apps que não declaram nada (Ajustes → Tela cheia dos apps; de fábrica, tela cheia). */
    fun display(declared: String, user: UserDisplay, appRequest: Boolean?, exitedThisSession: Boolean, byDefault: Boolean = true): Effective = when {
        exitedThisSession -> Effective(false, "user")
        user == UserDisplay.NEVER -> Effective(false, "user")
        user == UserDisplay.ALWAYS -> Effective(true, "user")
        appRequest != null -> Effective(appRequest, "app")
        declared.isNotEmpty() -> Effective(declared == DISPLAY_IMMERSIVE, "manifest")
        else -> Effective(byDefault, "default")
    }

    /** Um site antigo que não declara nada foi desenhado para tela de computador: precisa do zoom da página. */
    fun declaredZoom(declared: String, legacy: Boolean): String = declared.ifEmpty { if (legacy) ZOOM_PAGE else "" }

    /** Zoom da página inteira (pinça e toque duplo no documento). Falso = a moldura, os menus e os campos mantêm a escala. */
    fun zoom(declared: String, user: UserZoom): Effective = when {
        user == UserZoom.PAGE -> Effective(true, "user")
        user == UserZoom.FIXED -> Effective(false, "user")
        declared == ZOOM_PAGE -> Effective(true, "manifest")
        else -> Effective(false, "default")
    }

    /** `display` do manifesto: valor reconhecido ou null (o chamador avisa e usa o padrão). */
    fun parseDisplay(raw: String): String? = raw.trim().lowercase().takeIf { it == DISPLAY_STANDARD || it == DISPLAY_IMMERSIVE }

    /** `zoom` do manifesto. */
    fun parseZoom(raw: String): String? = raw.trim().lowercase().takeIf { it == ZOOM_FIXED || it == ZOOM_PAGE }

    /** Fonte do texto do app, em porcentagem, a partir da escala de fonte do sistema (ampliação de texto da acessibilidade). */
    fun textZoomPercent(fontScale: Float): Int = Math.round(fontScale.coerceIn(0.5f, 3f) * 100f)
}

/**
 * Escolhas do usuário por app (a tela de Detalhes grava; a janela do app lê antes de desenhar). Fica num arquivo pequeno em `files/`
 * (entra no backup do ecossistema) e NÃO em SharedPreferences: o app em modo offline estrito roda no processo selado, e o
 * SharedPreferences de um processo não enxerga o que o outro gravou depois de lido. O arquivo é relido quando muda.
 */
class WindowPrefs(context: Context) {
    private val file = File(context.applicationContext.filesDir, FILE)
    private var stamp = -1L
    private var cache: JSONObject = JSONObject()

    @Synchronized
    private fun load(): JSONObject {
        val now = if (file.isFile) file.lastModified() xor (file.length() shl 40) else 0L
        if (now != stamp) {
            cache = runCatching { if (file.isFile) JSONObject(file.readText()) else JSONObject() }.getOrDefault(JSONObject())
            stamp = now
        }
        return cache
    }

    private fun get(kind: String, appId: String): String = load().optJSONObject(kind)?.optString(appId, "").orEmpty()

    fun display(appId: String): WindowPolicy.UserDisplay = WindowPolicy.UserDisplay.of(get("display", appId))
    fun zoom(appId: String): WindowPolicy.UserZoom = WindowPolicy.UserZoom.of(get("zoom", appId))

    fun setDisplay(appId: String, v: WindowPolicy.UserDisplay) = set("display", appId, v.id)
    fun setZoom(appId: String, v: WindowPolicy.UserZoom) = set("zoom", appId, v.id)

    /** Escolha do usuário para o ícone "Sair da tela cheia" neste app; null = seguir a escolha geral. */
    fun exitIcon(appId: String): WindowPolicy.ExitIcon? = WindowPolicy.ExitIcon.of(get("exit", appId))
    fun setExitIcon(appId: String, v: WindowPolicy.ExitIcon?) = set("exit", appId, v?.id.orEmpty())

    /** Apps que não declaram `display`: abrem em tela cheia? */
    fun fullscreenByDefault(): Boolean = get("general", "display") != WindowPolicy.DISPLAY_STANDARD
    fun setFullscreenByDefault(on: Boolean) = set("general", "display", if (on) WindowPolicy.DISPLAY_IMMERSIVE else WindowPolicy.DISPLAY_STANDARD)

    /** Escolha geral (Ajustes), para os apps sem escolha própria. */
    fun generalExitIcon(): WindowPolicy.ExitIcon? = WindowPolicy.ExitIcon.of(get("general", "exit"))
    fun setGeneralExitIcon(v: WindowPolicy.ExitIcon) = set("general", "exit", v.id)
    fun effectiveExitIcon(appId: String): WindowPolicy.ExitIcon = WindowPolicy.exitIcon(exitIcon(appId), generalExitIcon())

    /** Ao remover o app: as escolhas dele saem junto. */
    fun forget(appId: String) { set("display", appId, ""); set("zoom", appId, ""); set("exit", appId, "") }

    @Synchronized
    private fun set(kind: String, appId: String, value: String) {
        val root = JSONObject(load().toString())
        val section = root.optJSONObject(kind) ?: JSONObject().also { root.put(kind, it) }
        if (value.isEmpty()) section.remove(appId) else section.put(appId, value)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "$FILE.tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        stamp = -1L
    }

    companion object { const val FILE = "quil-window.json" }
}
