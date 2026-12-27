package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission

/**
 * Cabeçalhos que o Quil acrescenta a TODA resposta do host virtual. São uma segunda camada de defesa,
 * além da checagem no Kotlin: pegam o que o WebView não deixa interceptar (WebSocket, formulários,
 * workers) e não podem ser removidos pelo JavaScript do app.
 *
 * A rede da PÁGINA tem três estados, que viram três políticas:
 *  - Internet PERMITIDA  -> sem CSP de rede (a página faz fetch, WebSocket, importa bibliotecas de CDN...).
 *  - Internet PERGUNTAR  -> CSP "https apenas": cada pedido https passa pelo Quil (shouldInterceptRequest), e o
 *                           primeiro pedido mostra o diálogo ao usuário. WebSocket/EventSource/http ficam bloqueados
 *                           até a permissão ser concedida (o app usa `Quil.ws`/`Quil.http`, que perguntam sozinhos).
 *  - Internet NEGADA     -> CSP offline: o app só enxerga a própria origem.
 */
object SecurityHeaders {

    /**
     * Inline/eval continuam liberados porque SFWAs dependem deles.
     *
     * LIMITE CONHECIDO, medido no WebView 145: WebRTC fala com a rede mesmo com a internet negada. A CSP
     * `webrtc 'block'` não teve efeito, e tirar `RTCPeerConnection` por script é contornável (um quadro vazio criado
     * pela página traz o construtor intacto). Ver docs/V45-LIMITES-MEDIDOS.md.
     */
    internal const val CSP_OFFLINE =
        "default-src 'self' data: blob: 'unsafe-inline' 'unsafe-eval'; " +
            "connect-src 'self' data: blob:; img-src 'self' data: blob:; media-src 'self' data: blob:; " +
            "font-src 'self' data:; style-src 'self' 'unsafe-inline'; frame-src 'self' data: blob:; " +
            "worker-src 'self' blob:; object-src 'none'; form-action 'self'; base-uri 'self'"

    internal const val CSP_ASK =
        "default-src 'self' https: data: blob: 'unsafe-inline' 'unsafe-eval'; " +
            "connect-src 'self' https: data: blob:; img-src 'self' https: data: blob:; media-src 'self' https: data: blob:; " +
            "font-src 'self' https: data:; style-src 'self' https: 'unsafe-inline'; frame-src 'self' https: data: blob:; " +
            "worker-src 'self' blob:; object-src 'none'; form-action 'self'; base-uri 'self'"

    /**
     * Respostas que não são páginas do app (erros, o script da ponte). Sem isto, um app com a internet negada abria um quadro num endereço que não existe e
     * usava o `WebSocket` daquela página de erro, que é da mesma origem e não tinha regra nenhuma (achado em 24/12/2026).
     */
    val CLOSED = mapOf("Content-Security-Policy" to "default-src 'none'; sandbox")

    fun build(state: (QuilPermission) -> PermState): Map<String, String> {
        val headers = linkedMapOf(
            "Cache-Control" to "no-cache",
            "X-Content-Type-Options" to "nosniff",
            "Referrer-Policy" to "no-referrer",
            "Permissions-Policy" to permissionsPolicy(state),
        )
        when (state(QuilPermission.NETWORK_INTERNET)) {
            PermState.ALLOW -> {}
            PermState.ASK -> headers["Content-Security-Policy"] = CSP_ASK
            PermState.DENY -> headers["Content-Security-Policy"] = CSP_OFFLINE
        }
        return headers
    }

    /** Site antigo: `<script src="http://...">` seria bloqueado por conteúdo misto; o endereço https do mesmo servidor quase sempre existe. */
    fun legacy(csp: String?): String = if (csp == null) "upgrade-insecure-requests" else "$csp; upgrade-insecure-requests"

    /** Conveniência para quem só tem o conjunto de permitidas (testes). */
    fun build(granted: Set<String>): Map<String, String> =
        build({ if (it.id in granted) PermState.ALLOW else PermState.DENY })

    /**
     * Câmera, microfone, GPS e sensores ficam desligados na própria página enquanto a decisão for NEGAR.
     * Em PERGUNTAR a página pode pedir, e o pedido cai no diálogo do Quil (onPermissionRequest).
     */
    fun permissionsPolicy(state: (QuilPermission) -> PermState): String {
        fun feature(name: String, perm: QuilPermission) = "$name=" + if (state(perm) != PermState.DENY) "(self)" else "()"
        return listOf(
            feature("camera", QuilPermission.CAMERA),
            feature("microphone", QuilPermission.MICROPHONE),
            feature("geolocation", QuilPermission.LOCATION),
            feature("accelerometer", QuilPermission.SENSORS),
            feature("gyroscope", QuilPermission.SENSORS),
            feature("magnetometer", QuilPermission.SENSORS),
            feature("ambient-light-sensor", QuilPermission.SENSORS),
            feature("clipboard-read", QuilPermission.CLIPBOARD),
            feature("clipboard-write", QuilPermission.CLIPBOARD),
        ).joinToString(", ")
    }

    fun permissionsPolicy(granted: Set<String>): String =
        permissionsPolicy { if (it.id in granted) PermState.ALLOW else PermState.DENY }
}
