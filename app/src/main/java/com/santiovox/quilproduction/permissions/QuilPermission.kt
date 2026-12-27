package com.santiovox.quilproduction.permissions

import android.Manifest
import android.os.Build

enum class Risk { LOW, MEDIUM, HIGH }

/** Estado de uma permissão para um app: permitida sempre, negada sempre, ou "perguntar quando usar". */
enum class PermState { ALLOW, DENY, ASK }

/** Resposta do usuário ao diálogo "este app quer usar X". */
enum class PromptResult {
    /** Permitir e lembrar. */
    ALLOW_ALWAYS,

    /** Permitir só até o app ser fechado. */
    ALLOW_ONCE,

    /** Negar até o app ser fechado (perguntará de novo na próxima abertura). */
    DENY_ONCE,

    /** Negar e lembrar. */
    DENY_ALWAYS,
}

/** Permissão especial do Android que o usuário liga numa tela de Configurações (não num diálogo). Ver [SpecialAccesses]. */
enum class SpecialAccess { ALL_FILES, OVERLAY, NOTIFICATION_LISTENER, USAGE_STATS, WRITE_SETTINGS, DND, BATTERY, EXACT_ALARM, DEVICE_ADMIN, ACCESSIBILITY_LOCK, TOUCH_SERVICE }

/** Grupo, só para organizar a tela de Detalhes. */
enum class PermGroup(val title: String) {
    FILES("Arquivos"),
    NETWORK("Rede e servidores"),
    COMPUTE("Linux e execução de comandos"),
    HARDWARE("Hardware"),
    PERSONAL("Dados pessoais"),
    DEVICE("Aparelho e sistema"),
}

/** Permissão do Termux para outros apps pedirem execução de comandos (definida pelo app Termux). */

private fun bluetoothPermissions(): List<String> =
    if (Build.VERSION.SDK_INT >= 31) listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT")
    else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

/** Antes do Android 10, contar passos não pede permissão (e pedir uma inexistente seria negado). */
private fun activityPermissions(): List<String> =
    if (Build.VERSION.SDK_INT >= 29) listOf(Manifest.permission.ACTIVITY_RECOGNITION) else emptyList()

/**
 * Catálogo de permissões que um app pode declarar no manifesto `quil+json` / `quil.json`.
 *
 * Nenhuma é "só na importação": cada uma tem três estados (permitir / negar / perguntar). O que o app declara serve
 * para mostrar na aprovação; o que ele USA sem ter declarado também gera pergunta, com aviso.
 *
 * - [androidPermissions]: permissões de execução do Android necessárias. Com [requireAll] = false, basta uma.
 *   Quem chama pede essas permissões no momento do uso (o Quil primeiro, o Android depois).
 * - [special]: precisa também de um acesso especial do Android (tela de Configurações).
 *
 * Não existem permissões "de mentira": se duas capacidades não podem ser separadas de verdade (quem pode rodar um
 * comando no Termux pode instalar pacotes no Termux), há uma permissão só, e a descrição diz isso.
 */
enum class QuilPermission(
    val id: String,
    val title: String,
    val description: String,
    val risk: Risk,
    val group: PermGroup,
    val androidPermissions: List<String> = emptyList(),
    val requireAll: Boolean = true,
    val special: SpecialAccess? = null,
) {
    STORAGE_FILES(
        "storage.files", "Arquivos (seletor)",
        "Abrir arquivos que você escolher no seletor do Android, salvar arquivos (pasta Download/<app> ou onde você escolher) e baixar arquivos.",
        Risk.MEDIUM, PermGroup.FILES,
    ),
    STORAGE_ALL(
        "storage.all", "Todos os arquivos do aparelho",
        "Ler, criar, alterar e apagar QUALQUER arquivo do armazenamento compartilhado (fotos, downloads, documentos, pastas de outros apps que o Android permita). " +
            "Exige liberar \"Acesso a todos os arquivos\" para o Quil no Android. Um app mal-intencionado pode apagar ou copiar seus arquivos.",
        Risk.HIGH, PermGroup.FILES,
        special = SpecialAccess.ALL_FILES,
    ),
    NETWORK_INTERNET(
        "network.internet", "Internet",
        "Carregar páginas, scripts, imagens e dados da internet (inclui Cloudflare Workers, Pages, R2 e D1), WebSocket e sockets para a internet, " +
            "downloads grandes, inclusive pela rede nativa do Quil, que ignora as restrições de CORS dos sites. Sem esta permissão o Quil " +
            "bloqueia esses acessos, mas no WebView NÃO o WebRTC (chamadas diretas) nem a conexão antecipada do navegador: um app ainda pode enviar " +
            "dados por elas. O modo offline estrito, nos detalhes do app, fecha tudo.",
        Risk.MEDIUM, PermGroup.NETWORK,
    ),
    NETWORK_LOCAL(
        "network.local", "Rede local",
        "Conversar com aparelhos da sua rede Wi-Fi (roteador, NAS, servidores locais, Tailscale) por HTTP, WebSocket, TCP e UDP, e descobrir serviços (mDNS). " +
            "Aceita http puro só aqui. Não inclui o próprio aparelho (localhost). " +
            "Atenção: com Internet também ligada, a página já pode alcançar dispositivos locais com HTTPS válido.",
        Risk.HIGH, PermGroup.NETWORK,
    ),
    NETWORK_LOOPBACK(
        "network.loopback", "Serviços deste aparelho (localhost)",
        "Conectar a programas que rodam NESTE aparelho (127.0.0.1): servidores do Linux do Quil (terminal, Jupyter, IA local), e também de QUALQUER outro " +
            "app que abra uma porta local confiando que só o próprio aparelho acessa.",
        Risk.HIGH, PermGroup.NETWORK,
    ),
    NETWORK_SERVER(
        "network.server", "Servidor no seu aparelho",
        "Abrir uma porta no aparelho e responder a outros dispositivos da rede (site, API, banco de dados, controle remoto, WebSocket, HTTPS). " +
            "Qualquer pessoa na mesma rede (ou no hotspot) poderá tentar acessar. Mantém o Quil rodando em segundo plano com notificação fixa.",
        Risk.HIGH, PermGroup.NETWORK,
    ),
    LINUX(
        "linux", "Linux isolado (máquina virtual)",
        "Rodar um Linux completo (Alpine, 32 bits) numa máquina virtual DENTRO deste app: Bash, Python, compiladores, FFmpeg, servidores e instalação de pacotes. " +
            "Os arquivos do Linux ficam no espaço deste app, separados dos outros apps. A rede do Linux só funciona com as permissões de rede do app. " +
            "Consome bastante memória, processador e bateria.",
        Risk.MEDIUM, PermGroup.COMPUTE,
    ),
    TERMUX(
        "termux", "Linux nativo",
        "Executar QUALQUER programa num Linux do próprio Quil: Python, Node.js, Git, SSH, compiladores, " +
            "FFmpeg, instalar pacotes e abrir servidores. Não precisa do app Termux nem de internet para começar. " +
            "Com o Modo de código confiável desligado (padrão), roda na máquina virtual isolada do Quil. Ligado (em Ajustes, só por você), " +
            "roda no Linux nativo, muito mais rápido, com a pasta e a confirmação de cada app. Em aparelhos com Linux 5.19 ou mais novo, o próprio " +
            "sistema impede o programa de abrir os dados dos outros apps do Quil; nos demais, um programa mal-intencionado poderia lê-los. " +
            "Só permita a apps em que você confia.",
        Risk.HIGH, PermGroup.COMPUTE,
    ),
    SHELL(
        "shell.sandbox", "Comandos isolados (shell)",
        "Rodar comandos do Android (sh e utilitários) num processo ISOLADO pelo próprio sistema: sem acesso aos seus arquivos, aos dados do Quil, aos dados de outros apps nem à rede. " +
            "Como em qualquer processo isolado do Android, ele enxerga o nome e os argumentos dos programas que outros comandos isolados " +
            "estejam rodando naquele momento. Pode gastar processador e bateria.",
        Risk.LOW, PermGroup.COMPUTE,
    ),
    ACCELERATOR(
        "accelerator", "Aceleração de modelos (NPU/GPU)",
        "Rodar modelos de IA (.onnx) no NNAPI do Android para usar a NPU, o DSP ou a GPU do aparelho. Isso exige um processo SEM isolamento, " +
            "com a identidade do Quil: um modelo malformado que explore uma falha do leitor do ONNX Runtime poderia ler dados dos outros apps do Quil. " +
            "Sem esta permissão os modelos rodam isolados, só na CPU (inclusive com XNNPACK). Só permita a apps em que você confia totalmente.",
        Risk.HIGH, PermGroup.COMPUTE,
    ),
    BLUETOOTH(
        "bluetooth", "Bluetooth",
        "Procurar aparelhos Bluetooth por perto, conectar e trocar dados (BLE e Bluetooth clássico/serial).",
        Risk.HIGH, PermGroup.HARDWARE,
        androidPermissions = bluetoothPermissions(),
    ),
    USB(
        "usb", "USB e serial",
        "Falar com aparelhos ligados por cabo USB/OTG (Arduino, ESP32, adaptadores seriais, equipamentos). O Android ainda pede autorização por aparelho.",
        Risk.HIGH, PermGroup.HARDWARE,
    ),
    NFC(
        "nfc", "NFC",
        "Ler e gravar etiquetas NFC encostadas no aparelho enquanto o app está na tela.",
        Risk.MEDIUM, PermGroup.HARDWARE,
    ),
    MIDI(
        "midi", "MIDI",
        "Enviar e receber mensagens de instrumentos e controladores MIDI (USB, Bluetooth ou virtuais).",
        Risk.LOW, PermGroup.HARDWARE,
    ),
    CAMERA(
        "camera", "Câmera",
        "Usar a câmera do aparelho (imagem, vídeo, leitura de QR).",
        Risk.HIGH, PermGroup.HARDWARE,
        androidPermissions = listOf(Manifest.permission.CAMERA),
    ),
    MICROPHONE(
        "microphone", "Microfone",
        "Gravar áudio pelo microfone e reconhecer fala.",
        Risk.HIGH, PermGroup.HARDWARE,
        androidPermissions = listOf(Manifest.permission.RECORD_AUDIO),
    ),
    LOCATION(
        "location", "Localização",
        "Saber onde você está (GPS), inclusive acompanhar o trajeto enquanto o app está aberto.",
        Risk.HIGH, PermGroup.PERSONAL,
        androidPermissions = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        requireAll = false,
    ),
    CONTACTS_READ(
        "contacts.read", "Ler contatos",
        "Ver nomes, telefones e e-mails da sua agenda.",
        Risk.HIGH, PermGroup.PERSONAL,
        androidPermissions = listOf(Manifest.permission.READ_CONTACTS),
    ),
    CONTACTS_WRITE(
        "contacts.write", "Criar e alterar contatos",
        "Adicionar contatos à sua agenda (e ler para isso).",
        Risk.HIGH, PermGroup.PERSONAL,
        androidPermissions = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS),
    ),
    CALENDAR_READ(
        "calendar.read", "Ler agenda (calendário)",
        "Ver seus calendários e compromissos.",
        Risk.HIGH, PermGroup.PERSONAL,
        androidPermissions = listOf(Manifest.permission.READ_CALENDAR),
    ),
    CALENDAR_WRITE(
        "calendar.write", "Criar e alterar compromissos",
        "Criar, alterar e apagar compromissos no seu calendário.",
        Risk.HIGH, PermGroup.PERSONAL,
        androidPermissions = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
    ),
    SENSORS(
        "sensors", "Sensores de movimento e ambiente",
        "Acelerômetro, giroscópio, magnetômetro, luz, proximidade, pressão, umidade, temperatura e rotação. Taxas altas (até 200 Hz) permitidas.",
        Risk.MEDIUM, PermGroup.HARDWARE,
    ),
    SENSORS_BODY(
        "sensors.body", "Sensores do corpo",
        "Batimentos cardíacos e outros sensores de saúde do aparelho.",
        Risk.HIGH, PermGroup.PERSONAL,
        androidPermissions = listOf(Manifest.permission.BODY_SENSORS),
    ),
    SENSORS_ACTIVITY(
        "sensors.activity", "Passos e atividade física",
        "Contador de passos e detector de passos.",
        Risk.MEDIUM, PermGroup.PERSONAL,
        androidPermissions = activityPermissions(),
    ),
    SCREEN_RECORD(
        "screen.record", "Gravar a tela",
        "Gravar em vídeo a tela do aparelho, inclusive o que outros apps mostrarem. O Android pede autorização a cada gravação e " +
            "uma notificação fica visível enquanto grava. Telas protegidas aparecem em preto.",
        Risk.HIGH, PermGroup.DEVICE,
    ),
    HEALTH_READ(
        "health.read", "Ler dados de saúde",
        "Ler do Conexão Saúde (Health Connect) os tipos que você autorizar no Android: passos, batimentos, exercícios, peso, distância.",
        Risk.HIGH, PermGroup.PERSONAL,
    ),
    HEALTH_WRITE(
        "health.write", "Gravar dados de saúde",
        "Criar registros no Conexão Saúde (passos, batimentos, exercícios, peso, distância).",
        Risk.HIGH, PermGroup.PERSONAL,
    ),
    VPN(
        "vpn", "VPN (WireGuard)",
        "Ligar uma VPN com a configuração fornecida pelo app. Ela pode encaminhar o tráfego deste aparelho pelo servidor escolhido; " +
            "quem controla o servidor vê para onde você se conecta. O Android pede autorização.",
        Risk.HIGH, PermGroup.NETWORK,
    ),
    WIDGETS(
        "widgets", "Widgets na tela inicial",
        "Mostrar informações deste app num widget da tela inicial (visíveis a quem olhar o aparelho).",
        Risk.LOW, PermGroup.DEVICE,
    ),
    CLIPBOARD(
        "clipboard", "Área de transferência",
        "Ler e escrever o que você copiou (senhas copiadas podem aparecer).",
        Risk.MEDIUM, PermGroup.DEVICE,
    ),
    NOTIFICATIONS(
        "notifications", "Notificações",
        "Mostrar notificações (limite de 10 por minuto); junto com \"Lembretes agendados\", também com o app fechado. O nome do app aparece em cada uma.",
        Risk.LOW, PermGroup.DEVICE,
    ),
    SCHEDULE(
        "schedule", "Lembretes agendados",
        "Agendar notificações para horas futuras, mesmo com o app fechado (o Android pode atrasar alguns minutos).",
        Risk.MEDIUM, PermGroup.DEVICE,
    ),
    IPC(
        "ipc", "Conversar com outros apps do Quil",
        "Trocar mensagens com outros apps do Quil que também tenham esta permissão e estejam abertos.",
        Risk.MEDIUM, PermGroup.DEVICE,
    ),
    NEXUS(
        "nexus", "Usar ferramentas de outros apps",
        "Pedir a outros apps do Quil que executem as ferramentas que eles declaram em quil.exports.json (ex.: reconhecer texto numa imagem). " +
            "Você escolhe qual app atende cada ferramenta; ela recebe só o que este app enviar naquela chamada e nada mais. " +
            "Uma ferramenta que usa a internet só roda com o seu aceite quando este app não tem rede.",
        Risk.MEDIUM, PermGroup.DEVICE,
    ),
    BACKGROUND(
        "background", "Segundo plano",
        "Manter o app rodando com o Quil quando você sai dele (aparece uma notificação fixa com o botão Parar). " +
            "Gasta bateria. Fechar o app o encerra, a menos que ele peça e você confirme que continue rodando fechado.",
        Risk.MEDIUM, PermGroup.DEVICE,
    ),
    OVERLAY(
        "overlay", "Tela flutuante",
        "Permitir que VOCÊ abra o app numa janela flutuante sobre outros apps (botão nos detalhes). " +
            "Exige liberar \"Exibir sobre outros apps\" para o Quil no Android.",
        Risk.HIGH, PermGroup.DEVICE,
        special = SpecialAccess.OVERLAY,
    ),
    OVERLAY_ELEMENTS(
        "overlay.elements", "Elementos sobre outros apps",
        "Mostrar, por conta própria, elementos sobre outros apps: ilha no topo, bolha, alça na borda, painel, filtro de cor e informações na tela. " +
            "Uma notificação fixa diz quais apps estão fazendo isso, com o botão Parar. Exige liberar \"Exibir sobre outros apps\" para o Quil no Android.",
        Risk.HIGH, PermGroup.DEVICE,
        special = SpecialAccess.OVERLAY,
    ),
    TOUCH_OUTSIDE(
        "touch.outside", "Tocar na tela fora do Quil",
        "Executar roteiros de toques, gestos e textos em outros apps. Cada roteiro só começa quando VOCÊ aperta Iniciar num painel do Quil, fica no app " +
            "que você escolheu e para com um toque em Parar ou ao bloquear a tela. Não atua em senhas, bancos, pagamentos, instalação de apps nem nas " +
            "Configurações. Exige ligar o serviço \"Quil: toques fora do app\" na acessibilidade do Android.",
        Risk.HIGH, PermGroup.DEVICE,
        special = SpecialAccess.TOUCH_SERVICE,
    ),
    INTERFACE(
        "interface", "Ser a interface do Quil",
        "Ver a lista dos seus apps do Quil (nomes, ícones, pastas e datas), abri-los, organizá-los e, se VOCÊ aceitar, ser a tela que abre pelo ícone do Quil. " +
            "Não vê os dados dos outros apps nem muda permissões. Para voltar: segure o ícone do Quil e toque em Interface original.",
        Risk.HIGH, PermGroup.DEVICE,
    ),
    LAUNCHER(
        "launcher", "Tela inicial e apps instalados",
        "Ver a lista de apps instalados no aparelho (ela revela o que você usa), abri-los e, se VOCÊ escolher, ser a tela inicial do " +
            "Android (botão Início). Para voltar ao launcher de antes: Configurações do Android > Apps padrão > Tela inicial.",
        Risk.HIGH, PermGroup.DEVICE,
    ),
    WALLPAPER(
        "wallpaper", "Papel de parede",
        "Trocar o papel de parede da tela inicial e da tela de bloqueio.",
        Risk.LOW, PermGroup.DEVICE,
        androidPermissions = emptyList(),
    ),
    LOCKSCREEN(
        "lockscreen", "Aparecer sobre a tela de bloqueio",
        "Mostrar este app por cima da tela de bloqueio sem desbloquear (relógio, alarme, painel de casa). Quem pegar o aparelho " +
            "bloqueado verá o que o app mostrar. O app NÃO substitui a tela de bloqueio do Android e não desbloqueia o aparelho.",
        Risk.HIGH, PermGroup.DEVICE,
    ),
    TILES(
        "tiles", "Blocos nas configurações rápidas",
        "Pôr até 3 blocos do app nas configurações rápidas (a cortina do Android). Você escolhe adicioná-los; o toque abre o app.",
        Risk.LOW, PermGroup.DEVICE,
    ),
    CONTROL_CENTER(
        "controlcenter", "Central de controle",
        "Ver e mudar o volume, a lanterna, o brilho da tela (com o acesso especial \"Alterar configurações do sistema\" dado ao Quil) " +
            "e o modo Não Perturbe (com o acesso a \"Não perturbe\"); controlar a mídia que toca em outros apps (com o acesso a notificações); " +
            "abrir os painéis de Wi-Fi, internet, NFC e volume do Android.",
        Risk.MEDIUM, PermGroup.DEVICE,
    ),
    NOTIFICATIONS_READ(
        "notifications.read", "Ler notificações de outros apps",
        "Ver as notificações de TODOS os apps do aparelho (de quem é, título e texto) e dispensá-las. Exige liberar \"Acesso a notificações\" " +
            "para o Quil no Android. Notificações podem conter mensagens, códigos de verificação e dados pessoais.",
        Risk.HIGH, PermGroup.PERSONAL,
        special = SpecialAccess.NOTIFICATION_LISTENER,
    ),
    WIDGETS_HOST(
        "widgets.host", "Widgets de outros apps",
        "Mostrar dentro deste app widgets de outros apps instalados (relógio, agenda, e-mail, música...), como numa tela inicial. " +
            "O widget mostra o que mostraria na tela inicial (pode incluir mensagens e compromissos). O Android pede a sua autorização para cada widget.",
        Risk.HIGH, PermGroup.DEVICE,
    ),
    APPS_USAGE(
        "apps.usage", "Uso dos apps",
        "Saber quais apps você usou e por quanto tempo (para telas iniciais mostrarem recentes e mais usados). Exige liberar " +
            "\"Acesso ao uso\" para o Quil no Android.",
        Risk.HIGH, PermGroup.PERSONAL,
        special = SpecialAccess.USAGE_STATS,
    ),
    SCREEN_LOCK(
        "lockscreen.lock", "Bloquear a tela",
        "Apagar a tela e bloquear o aparelho na hora, como o botão liga/desliga (por exemplo, dois toques numa tela inicial). " +
            "Exige ativar o Quil como administrador do aparelho só com a política \"bloquear a tela\": com ela o Quil não apaga " +
            "dados, não muda a senha e não vê nada. Depois do bloqueio, o Android pode pedir o PIN em vez da digital.",
        Risk.MEDIUM, PermGroup.DEVICE,
        special = SpecialAccess.DEVICE_ADMIN,
    );

    companion object {
        fun fromId(id: String): QuilPermission? = entries.firstOrNull { it.id == id }

        /** Permissões que podem ser concedidas (declaradas e conhecidas). */
        fun grantable(ids: Collection<String>): Set<String> = ids.filter { fromId(it) != null }.toSet()
    }
}
