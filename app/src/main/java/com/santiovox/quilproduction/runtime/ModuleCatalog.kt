package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.runtime.ModuleStatus.PARTIAL
import com.santiovox.quilproduction.runtime.ModuleStatus.TERMUX
import com.santiovox.quilproduction.runtime.ModuleStatus.TESTED
import com.santiovox.quilproduction.runtime.ModuleStatus.UNVERIFIED

/** Até onde cada parte do SDK foi comprovada. Atualize só com evidência (veja docs/AUDITORIA-V3.md). */
enum class ModuleStatus(val id: String) {
    /** Exercitado de ponta a ponta no emulador desta versão. */
    TESTED("tested"),

    /** Parte testada; parte depende de hardware ou de condições que o emulador não reproduz. */
    PARTIAL("partially_tested"),

    /** Implementado e compilado, mas não validado em hardware real. */
    UNVERIFIED("implemented_unverified"),

    /** Depende do app Termux instalado e configurado pelo usuário. */
    TERMUX("requires_termux"),
}

class ModuleInfo(
    val namespace: String,
    val status: ModuleStatus,
    val permissions: List<String> = emptyList(),
    val note: String = "",
)

/** O que o Quil oferece (e o que NÃO oferece), consultável pelo app em `Quil.capabilities()`. */
object ModuleCatalog {
    private fun m(ns: String, status: ModuleStatus, vararg perms: String, note: String = "") = ModuleInfo(ns, status, perms.toList(), note)

    val modules: List<ModuleInfo> = listOf(
        m("app", TESTED), m("permissions", TESTED), m("capabilities", TESTED), m("logs", TESTED),
        m("feedback", TESTED, note = "central local Feedback e Erros; formulário nativo não exercitado pelo teste (envio direto sim)"),
        m("errors", TESTED, note = "erros não tratados com rastro; erros de scripts de outra origem só com a mensagem (o navegador esconde)"),
        m("diagnostics", TESTED, note = "só os registros do próprio app"),
        m("crashes", TESTED, note = "atalho de diagnostics.list para quedas e falhas"), m("developerNotes", TESTED, note = "atalho de diagnostics.notes"),
        m("launcher", PARTIAL, "launcher", note = "lista, abertura e tela inicial do Quil testadas; a escolha do launcher no diálogo do Android não"),
        m("interface", PARTIAL, "interface", note = "o app vira a tela do Quil: experiência de 30 s, volta sozinha se falhar; importar, exportar, permissões e ajustes continuam nas telas do Quil"),
        m("forge", PARTIAL, note = "linguagens e motores que o app oferece no manifesto (languages, engines); o compilador roda isolado, sem rede nem dados"),
        m("session", PARTIAL, note = "continuar em outro aparelho por código na rede local ou arquivo, com o que o navegador guarda (localStorage, IndexedDB, OPFS, caches) e uma sessão por pessoa; permissões, segredos e Service Workers não vão junto; testado entre duas instalações do mesmo emulador, não entre aparelhos físicos"),
        m("wallpaper", PARTIAL, "wallpaper", note = "tela inicial testada; tela de bloqueio não"),
        m("lockscreen", PARTIAL, "lockscreen", note = "aparecer sobre o bloqueio e bloquear de verdade testados no emulador (acessibilidade mantém a digital; administrador exige PIN, medido); requestUnlock não"),
        m("tiles", PARTIAL, "tiles", note = "gravar e listar testados; o toque no bloco da cortina não"),
        m("access", PARTIAL, note = "estado dos acessos especiais do Quil e a tela do Android para ligá-los"),
        m("controlCenter", PARTIAL, "controlcenter", note = "volume, lanterna, brilho (acesso especial), Não Perturbe (acesso especial), mídia de outros apps (acesso a notificações), painéis do Android; não substitui a central do sistema"),
        m("zoom", PARTIAL, note = "zoom seletivo por componente (pinça, toque duplo, teclado, botões na tela) e escala fixa da página testados no emulador, inclusive com TalkBack e a Lupa do Android; dedos reais em aparelho físico, mouse e touchpad não"),
        m("display", PARTIAL, note = "informações da tela, brilho da janela, taxa preferida, recorte, avisos de mudança, controles (virtuais) e janela compacta (pip) testados no emulador; aparelho físico, controle físico e HDR não"),
        m("performance", PARTIAL, note = "perfil por app, teto de quadros, escala, threads e medição testados no emulador; sessão de 20 minutos em aparelho físico não"),
        m("compat", TESTED, note = "provas de abertura por motor e aparelho; \"jogável\" só a pessoa afirma"),
        m("customization", PARTIAL, note = "tema do sistema, paleta dinâmica, cores do papel de parede, CSS e gestos testados no emulador; mudar o tema do sistema não existe no Android"),
        m("appWidgets", PARTIAL, "widgets.host", note = "widgets de outros apps numa camada nativa sobre a página; vincular, posicionar, listar e remover testados no emulador; a tela de configuração de widgets não"),
        m("notificationListener", UNVERIFIED, "notifications.read", note = "notificações de outros apps com o acesso a notificações; as do Quil nunca"),
        m("files", TESTED, "storage.files", note = "abrir, salvar, gravar no mesmo arquivo e pasta escolhida pelo usuário testados com o seletor real do Android no emulador; o acesso à pasta vale enquanto o app está aberto"),
        m("fs", TESTED, note = "scope all: storage.all"), m("sql", TESTED, note = "FTS4 (sem FTS5); banco cifrado com SQLCipher"),
        m("http", TESTED, "network.internet", "network.local", "network.loopback"), m("download", TESTED, "network.internet", "network.local", "network.loopback"),
        m("ws", TESTED, "network.internet", "network.local", "network.loopback"), m("tcp", TESTED, "network.internet", "network.local", "network.loopback", "network.server"),
        m("udp", PARTIAL, "network.local", note = "multicast não validado"), m("net", TESTED),
        m("discovery", PARTIAL, "network.local", "network.server", note = "testado só na rede do emulador"),
        m("mqtt", PARTIAL, "network.internet", "network.local", "network.loopback", note = "Cliente MQTT 3.1.1 em JavaScript; testado contra um broker de teste"),
        m("server", TESTED, "network.server"),
        m("tunnel", PARTIAL, "network.server", "network.internet", note = "localhost.run nativo testado pela internet; pinggy, serveo, ssh próprio e cloudflare (Linux) não; termux: apps antigos"),
        m("ssh", TESTED, "network.internet", "network.local", "network.loopback", note = "engine native (JSch): exec, SFTP, chave no cofre e chave do servidor testados contra o OpenSSH do Linux interno; engine linux: openssh não testado"),
        m("shell", TESTED, "shell.sandbox"),
        m("termux", PARTIAL, "termux", note = "sem o app Termux (nunca usado): com o Modo de código confiável ligado pelo usuário, Linux nativo (o Linux do Quil: Alpine, proot próprio e repositório que vem no app; instala sem internet; pkg/pip/npm testados no emulador x86_64; ambientes do Termux de antes da 4.13 continuam até termux.internal.migrate()); desligado, máquina virtual com os caminhos do Termux; ARM64 não testado"),
        m("linux", TESTED, "linux", "termux", note = "linux: máquina virtual Alpine x86 interna (testada); só termux: Linux nativo com o Modo de código confiável, senão a máquina virtual"),
        m("packages", PARTIAL, "linux", "termux", note = "instalar e remover (apk, dpkg, pkg, pip, npm) testados; inventário, lock, verify, restore, conflitos e licenças testados com pip, npm e apk no Linux nativo x86_64 e, na máquina virtual, com apk (inventário, lock, remoção e restauração online); ARM64 e restauração offline de pacotes do sistema que não vêm no app não"),
        m("languages", PARTIAL, "linux", "termux", note = "Quil.languages (um contrato só): bash, lua, perl, ruby, php, TypeScript, C, C++, Go e Java testados no Linux nativo x86_64; lua e perl também na máquina virtual; Rust, Kotlin, R e qualquer ARM64 não; a evidência por linguagem e motor está em Quil.languages.list() (verified)"),
        m("python", TESTED, "linux", "termux", note = "engine native: CPython 3.14 isolado, sem permissão, só 64 bits (testado no emulador x86_64); engine linux: permissão linux ou termux"),
        m("node", TESTED, "linux", "termux", note = "engine native: Node.js 26 isolado, sem permissão, só 64 bits (testado no emulador x86_64); engine linux: nodejs no Linux interno"),
        m("compiler", PARTIAL, "linux", "termux", note = "C e C++ testados no Linux interno; Go só por Quil.languages (go build); Rust não"),
        m("git", TESTED, "linux", "termux"),
        m("ffmpeg", TESTED, "linux", "termux", note = "instale ffmpeg no Linux interno; sem aceleração por hardware"),
        m("terminal", TESTED, "linux", "termux", "network.loopback", note = "máquina virtual e Linux nativo (PTY direto, sem porta) testados"),
        m("ocr", TESTED, note = "Tesseract embutido (por, eng); engine termux usa a permissão termux"),
        m("wasm", TESTED, note = "processo isolado do WebView"), m("pyodide", TESTED, note = "declare runtimes: pyodide"),
        m("ts", TESTED, note = "declare runtimes: typescript"), m("runtimes", TESTED),
        m("models", PARTIAL, "accelerator", note = "ONNX isolado (cpu, xnnpack) e, com a permissão accelerator, NNAPI em processo não isolado: testados em x86_64 no emulador (NNAPI só na referência em CPU, mais lento que a CPU); qualify mede e escolhe o caminho; em ARM64 só no tradutor do emulador, onde falhou ao carregar; NPU de fabricante não validada"),
        m("overlay", TESTED, "overlay.elements", note = "Interpolar quadros de outro app não tem API pública no Android"),
        m("touch", TESTED, "touch.outside", note = "O usuário inicia cada roteiro num painel do Quil"),
        m("widgets", TESTED, "widgets"), m("health", TESTED, "health.read", "health.write", note = "Android 14+; testado no Android 17"),
        m("vpn", TESTED, "vpn", note = "WireGuard; testado contra um servidor de teste"),
        m("ar", PARTIAL, "camera", note = "câmera + sensores, 3D, cena three.js e WebXR testados no emulador; ARCore não: o emulador usado não cria sessões e não há aparelho certificado"),
        m("hardware", TESTED, note = "perfil e temperatura; NPU e DSP só pelo NNAPI (ver compute e models)"),
        m("compute", PARTIAL, note = "Vulkan (GLSL compilado no aparelho) e OpenGL ES 3.1 isolados, roteador com medição e quadros binários: testados no emulador (GPU do PC pelo gfxstream). OpenCL do fabricante e NPU/DSP pelo NNAPI: só em aparelho com o driver (o emulador não tem); QNN/Hexagon: presença apenas; relatório com ONNX Runtime (XNNPACK, NNAPI, WebGPU presentes) e recomendação"),
        m("llm", TESTED, note = "llama.cpp na CPU e na GPU (Vulkan, 64 bits, gpu: true|'auto'), processo isolado; testado no emulador x86_64 (na GPU do emulador foi mais lento que a CPU); 32 bits só até 1 GB (não testado)"),
        m("accounts", PARTIAL, "network.internet", note = "OAuth 2.0/OIDC com PKCE, handles opacos e revogação: testado contra servidor OIDC local; contas Google do aparelho dependem do cliente OAuth registrado (pacote + SHA-1) e não foram testadas com o Google"),
        m("google", UNVERIFIED, "network.internet", note = "Drive e Gmail sobre Quil.accounts.fetch; não exercitados contra o Google (falta o cliente OAuth registrado e uma conta no aparelho)"),
        m("login", TESTED, note = "perfis do Quil no aparelho, sem servidor: entrar, sair e id diferente por app testados; a confirmação por digital não foi exercitada"),
        m("crypto", TESTED), m("auth", PARTIAL, note = "diálogo biométrico não exercitado"), m("secrets", TESTED, note = "regra auth recusa sem autenticação recente (testado); desbloquear com PIN/digital não exercitado"), m("archive", TESTED, note = "lê zip, 7z, rar 4 e 5, tar, gz, bz2, xz, zst, lz4, cab, lha, iso e cpio; cria zip, 7z, tar e tar.gz; RAR com senha não abre"), m("backup", TESTED), m("vector", TESTED),
        m("ai", PARTIAL, "network.internet", "network.local", "network.loopback", note = "Cliente de APIs compatíveis com OpenAI (testado contra servidor de teste); o modelo roda fora da página"),
        m("location", TESTED, "location"),
        m("gnss", UNVERIFIED, "location", note = "satélites por constelação, NMEA e medições brutas do receptor (V5); depende do chip: medir no aparelho"), m("contacts", PARTIAL, "contacts.read", "contacts.write", note = "listar e criar testados; seletor e editor não"),
        m("calendar", TESTED, "calendar.read", "calendar.write"),
        m("sensors", TESTED, "sensors", "sensors.body", "sensors.activity"), m("device", TESTED), m("screen", TESTED, "screen.record", note = "gravação pede consentimento do Android a cada vez"), m("events", TESTED),
        m("system", PARTIAL, note = "configurações, discador e abrir arquivo verificados; SMS e e-mail não"), m("share", TESTED), m("print", TESTED), m("media", TESTED, "storage.files", note = "saveToGallery não exercitado"),
        m("speech", UNVERIFIED, "microphone"), m("tts", TESTED, note = "voz do Android ou a offline do Quil (eSpeak NG)"), m("camera", PARTIAL, "camera", "microphone", note = "foto, vídeo e leitura de imagem testados; leitura ao vivo de código físico e takePhoto não"),
        m("clipboard", TESTED, "clipboard"), m("notifications", TESTED, "notifications"),
        m("scheduler", TESTED, "schedule", "notifications", "termux", note = "scripts com o processo encerrado, em repouso profundo simulado (18 ms de atraso com alarmes exatos ligados; ~2 min sem) e por acontecimento (when) testados no emulador; termux: só apps antigos"),
        m("background", TESTED, "background"), m("ipc", TESTED, "ipc"),
        m("nexus", PARTIAL, "nexus", note = "ferramentas entre apps (quil.exports.json): catálogo, escolha do usuário, execução isolada em Node, Python, wasm (ABI quil-wasm/1) e shell (/system/bin/sh) e revogação no meio da chamada, testados no emulador x86_64 (inclusive no processo estrito); ARM64 e Android 8/9 não exercitados"),
        m("bluetooth", PARTIAL, "bluetooth", note = "BLE testado com periférico virtual; serial clássica e aparelhos reais não"),
        m("usb", UNVERIFIED, "usb"), m("serial", UNVERIFIED, "usb"), m("nfc", UNVERIFIED, "nfc"),
        m("midi", PARTIAL, "midi", note = "testado com instrumento virtual"),
        m("escpos", UNVERIFIED, note = "Gera comandos de impressora térmica; envie por bluetooth, usb ou tcp"),
    )

    val unsupported: List<Pair<String, String>> = listOf(
        "pip no Python nativo, npm no Node nativo, Python e Node nativos em 32 bits" to "Pacotes só no engine 'linux' (Linux interno, emulado). Os motores nativos trazem a biblioteca padrão e só existem em arm64-v8a e x86_64.",
        "Substituir a central de controle (cortina) ou a tela de bloqueio segura" to "O Android não permite: use Quil.tiles (blocos rápidos), Quil.lockscreen.show (sobre o bloqueio) e Quil.launcher (tela inicial).",
        "Linux de 64 bits, instruções SSE4/AVX ou vários núcleos no Linux interno" to "O emulador é um PC de 32 bits; esses programas não rodam (ex.: o CMake do Alpine).",
        "apt na máquina virtual" to "A máquina virtual é Alpine: use apk (Quil.packages). Os comandos pkg/apt valem também no Linux nativo (feitos pelo apk); o apt de verdade, com Ubuntu, Debian, Fedora ou Arch completos (Quil.linux.distro), só no Linux nativo, com o Modo de código confiável ligado pelo usuário.",
        "Bloquear o WebRTC com a internet negada no WebView comum" to "Use o modo offline estrito (V5): apps sem permissão de rede nascem nele e o sistema recusa qualquer conexão do processo; confira Quil.app.info().isolation.",
        "PTY no shell isolado" to "Use Quil.terminal com a permissão linux.",
        "Modelo de linguagem (Quil.llm) em NPU ou DSP" to "Quil.llm roda na CPU e, opcionalmente, na GPU (Vulkan, 64 bits, gpu: true|'auto'); o llama.cpp embutido não tem back-end de NPU. Para NPU use modelos .onnx em Quil.models com accelerator 'nnapi'.",
        "QNN/Hexagon (Qualcomm), ENN (Samsung) ou NeuroPilot (MediaTek) pelo SDK do fabricante" to "Não integrados: o ONNX Runtime embutido não tem o provedor QNN e nada foi validado em aparelho com NPU. O Quil só alcança a NPU pelo NNAPI do Android, quando o fabricante a expõe como dispositivo; Quil.compute.accelerators() diz se um dispositivo NPU/GPU executou o modelo de teste (no emulador há só a referência em CPU).",
        "Aceleração de modelo .onnx sem a permissão accelerator" to "Sem ela o modelo roda isolado, na CPU ou no XNNPACK. O accelerator 'nnapi' (NPU/DSP/GPU) exige a permissão accelerator, de alto risco, porque o NNAPI não funciona em processo isolado.",
        "Conexão Saúde antes do Android 14" to "Não disponível.",
        "VPN que não seja WireGuard" to "Use o app de VPN do usuário.",
        "Ler o que está escrito em outros apps" to "O Quil não entrega isso. Quil.touch toca em outros apps com um roteiro que o usuário inicia; Quil.overlay mostra coisas por cima.",
        "Execução garantida com o app fechado" to "Quil.background.keepAlive(true, {afterClose: true}) mantém o app rodando, sem garantia do Android; para tarefas curtas, Quil.scheduler.",
        "Localização o tempo todo em segundo plano" to "Só com o app aberto ou mantido pelo Quil; o Android limita as atualizações.",
        "Ligações diretas, SMS enviados sem confirmação, leitura de SMS" to "Só abrir o discador ou o app de SMS preenchido.",
        "Captura ou gravação de tela sem consentimento" to "Quil.screen.record pergunta a cada vez; telas protegidas ficam pretas.",
        "SharedArrayBuffer/threads de WebAssembly em qualquer aparelho" to "Declare threads: true e teste self.crossOriginIsolated: só um WebView recente aceita (o do emulador, 145, não). Sem isso, divida entre Web Workers.",
        "Cartões de pagamento e elementos seguros por NFC" to "Só etiquetas NDEF.",
    )

    val limits: Map<String, Any> = linkedMapOf(
        "streamsPerApp" to 64,
        "httpResponseBytes" to NativeHttp.MAX_RESPONSE_BYTES,
        "httpRequestBytes" to NativeHttp.MAX_REQUEST_BYTES,
        "shellProcessesPerApp" to 4,
        "shellOutputBytes" to ShellProtocol.MAX_OUTPUT,
        "termuxStdinChars" to TermuxProtocol.MAX_STDIN_CHARS,
        "termuxOutputChars" to 51_200,
        "scheduledJobsPerApp" to Scheduler.MAX_PER_APP,
        "ipcMessageChars" to 256 * 1024,
        "secretsPerApp" to SecretVault.MAX_ITEMS,
        "wasmModuleBytes" to IsolateRunner.MAX_WASM_BYTES,
        "wasmResultBytes" to IsolateRunner.MAX_RESULT_BYTES,
        "modelBytes" to OnnxProtocol.MAX_MODEL_BYTES,
        "scriptJobCodeChars" to ScriptJobs.MAX_CODE_CHARS,
        "healthRecordsPerWrite" to 500,
    )
}
