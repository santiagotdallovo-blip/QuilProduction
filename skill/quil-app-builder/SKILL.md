---
name: quil-app-builder
description: Cria e corrige aplicativos para o Quil Production 4.x no Android (um arquivo .html ou um pacote .quil/.quilpatch) a partir de uma descrição, com o SDK window.Quil 4.13.0. Cobre arquivos, SQLite, rede, servidor HTTP no aparelho, SSH, contas conectadas (OAuth), Python e Node nativos, Linux próprio do Quil (sem Termux), distribuições completas, WASM, IA no aparelho (ONNX, GGUF, NPU medida), GPU (Vulkan, OpenGL ES, OpenCL), controles, desempenho por app, voz e OCR offline, compactados (RAR, 7z), câmera, sensores, Bluetooth, USB, NFC, widgets, tela inicial, notificações, agendamentos, segundo plano, Android TV, ferramentas entre apps (Nexus) e continuidade entre aparelhos. Use sempre que alguém pedir um app, ferramenta, jogo, painel, IDE, servidor ou automação para o Quil, ou mostrar um erro de um app do Quil.
---

# Quil App Builder (SDK window.Quil 4.13.0)

<!-- gerado:inicio edicao -->
> **Edição desta skill:** SDK `window.Quil` **4.13.0** · APK Quil Production **4.13.0 (65)** · Android 8.0+ (targetSdk 36) · catálogo `scripts/api.json` `d202aad20d0e` (`scripts/edition.json` traz os mesmos dados).
> **Descubra a versão do aparelho antes de usar qualquer função** (`Quil.version`, `Quil.app.info()`, `Quil.capabilities()`). Uma cópia desta skill que cite outro SDK (2.x, 3.x ou um 4.x anterior) é **antiga**: peça ao usuário a edição atual (tela **Skill para agentes** do Quil, "Enviar pacote da skill") e não presuma funções que a sua lista não traz.
<!-- gerado:fim edicao -->

O **Quil Production** é um app Android que importa um arquivo (`.html` ou `.quil`) e o roda como aplicativo, com origem
própria, permissões por app e um SDK nativo `window.Quil`. Quem usa não precisa programar, compilar nem configurar nada:
**sua entrega é o arquivo pronto**.

## Regras que nunca se quebram

1. **Só use APIs que existem.** A lista completa, com parâmetros, retornos, permissões e erros, está em
   [references/api/quil.d.ts](references/api/quil.d.ts). Se não está lá, não existe. Rode `node scripts/validate.mjs <app>`
   antes de entregar: ele recusa chamadas `Quil.*` inventadas.
2. **Peça o mínimo de permissões e na hora de usar** (depois de um toque, explicando por quê). O app deve abrir e fazer
   algo útil sem nenhuma permissão. Trate `permission_denied` sem insistir.
3. **Não prometa o que não foi comprovado.** Cada módulo tem um status (tabela abaixo e `Quil.capabilities()`). Para o que
   depende de Linux emulado, hardware ou condição do aparelho, detecte antes, mostre um aviso claro e ofereça alternativa.
   **Nunca peça para instalar o Termux:** o Quil não o usa (V5). O Linux do Quil é a máquina virtual isolada (permissão
   `linux`) ou, só com o Modo de código confiável que o usuário liga em Ajustes, o Linux nativo (permissão `termux`).
4. **Dados e segredos:** nunca coloque senha, token ou chave dentro do arquivo; peça ao usuário e guarde com `Quil.secrets`.
5. **Falhas nunca em silêncio:** `try/catch` com mensagem útil em cada chamada do SDK.
6. Se o pedido esbarrar em [references/limitations.md](references/limitations.md), diga ANTES de começar e proponha a alternativa.
7. **Feedback e erros (4.4.0+):** todo app tem um botão de feedback (`Quil.feedback.open()` ou `Quil.feedback.button()`),
   registra os erros que trata (`Quil.errors.report`) e traz as notas da versão (`quil.development.json` ou
   `<script type="application/quil-dev+json">`). Veja [modules/feedback-errors](references/modules/feedback-errors.md).

## Instrução obrigatória de criação e atualização

<!-- gerado:inicio instrucao -->
**Instrução obrigatória de criação e atualização (V5).** Vale para qualquer IA que crie ou altere um app para o Quil, com esta skill ou com o agente interno.

1. **Descubra primeiro a versão e as capacidades efetivas** (`Quil.version`, `Quil.app.info()`, `Quil.capabilities()`, `Quil.hardware.profile()`, `Quil.display.info()` e `Quil.compute.accelerators()` quando existirem). Na dúvida, parta do caminho conservador com detecção.
2. **Para atualização**, leia o manifesto e o conteúdo do app; liste SDKs e dependências, origem, permissões, dados e compatibilidade com a V5. Diferencie SDK do Quil, API Android, versão de cada biblioteca e versão do app. Confirme com o usuário o que for apenas inferido.
3. **Procure ferramentas locais compatíveis antes de duplicar funções**, sem perder a liberdade de fazer melhor. Explique a escolha se ela afetar custo, privacidade ou compatibilidade. Escolha o caminho local mais adequado, configure a superfície antes de desenhar e trate recusas.
4. **Interface de aplicativo em tela cheia, sem o usuário precisar pedir**, com legibilidade e acesso à saída preservados: `viewport` com `width=device-width, initial-scale=1, viewport-fit=cover`, altura com `100vh` seguida de `100dvh`, áreas seguras (`env(safe-area-inset-*)`) aplicadas uma vez no contêiner raiz, medidas fluidas (`%`, `rem`, `clamp()`), foco visível, `<main>` e `lang`. Sem zoom acidental nos controles (nunca `user-scalable=no`); permita ampliação localizada onde fizer sentido (mapa, foto, PDF, canvas, editor: `data-quil-zoom` ou `Quil.zoom.attach`) e respeite a escolha do usuário (Detalhes → Janela). App novo abre em tela cheia desde o primeiro desenho: declare `"display": "immersive"` no manifesto (os modelos `templates/single.html` e `templates/bundle` já declaram; o Quil mantém a saída: ícone que some sozinho, Voltar e a tecla Esc). Só troque para `"standard"` se o app depende das barras do sistema, e diga o motivo nas notas da versão. O layout reage às dimensões disponíveis, ao teclado, à fonte maior e à entrada: não fixe escala nem largura por modelo de aparelho. Detalhes: `references/app-quality.md`, seção "Tela: a política padrão".
5. **Use somente métodos que o catálogo e a versão-alvo descrevem** (`references/api/quil.d.ts`). Peça acesso apenas quando a ação o exigir.
6. **Servidor:** use a URL efetivamente retornada pelo Quil (`srv.urls`), confirme com `srv.check()`, dê um endereço fixo com `hostname` (`http://nome.local:porta`), mostre o QR (`srv.qr()`) e diga que `127.0.0.1` só abre no próprio aparelho; nunca copie `0.0.0.0`, `::` nem monte endereço por palpite.
7. **Aceleração:** identifique a rota medida e a alternativa real; uma sonda que rodou não prova que o modelo foi delegado.
8. **Entregue feedback acessível e notas por versão** (`Quil.feedback.button()`, `quil.development.json`).
9. **Limitações do Quil:** registre, em lista separada (`quil.limitations.json` ou o bloco `<script type="application/quil-limitations+json">`), apenas limitações do Quil que você encontrou, cada uma com evidência e efeito. **Uma hipótese continua hipótese** (`"confidence": "hypothesis"`). Nunca invente obstáculo para justificar código incompleto. Sem ocorrências, use lista vazia (`"items": []`).
10. **Valide o pacote** (`node scripts/validate.mjs`; ele também avisa layout rígido, viewport sem `viewport-fit=cover`, altura só em `vh`, foco invisível e imagem sem `alt`), abra a interface, exercite erro, recuperação, fluxo principal e migração.
11. **Em atualização, prefira o menor patch seguro**, não reescreva o que o usuário não pediu para mudar e diga explicitamente o que não foi testado.
<!-- gerado:fim instrucao -->

## Fluxo de trabalho

1. Entenda o pedido; pergunte (até 3 perguntas) só se a resposta mudar o resultado; senão declare premissas.
2. Formato: arquivo único para ferramentas simples; pacote `.quil` para vários arquivos, jogos com assets, WASM, builds.
   Veja [references/manifest.md](references/manifest.md) e os modelos em [templates/](templates/).
3. Escolha módulos e permissões (tabela abaixo); leia o guia de cada um antes de codar.
4. Escreva o app com interface de celular (alvos ≥ 48 px, fonte ≥ 16 px em campos, modo escuro, nada só no hover) e
   siga [references/app-quality.md](references/app-quality.md): responsivo, offline, desempenho, dados, falhas e plano B.
5. Detecte o ambiente: `if (!window.Quil)` mostre "abra no Quil"; consulte `Quil.capabilities()` para hardware e módulos.
6. Valide: `node scripts/validate.mjs <arquivo-ou-pasta>`. Teste a lógica no navegador com [scripts/mock-quil.js](scripts/mock-quil.js).
7. Empacote: `python scripts/pack.py pasta saida.quil` (assinatura opcional: `node scripts/sign.mjs`).
8. Entregue o arquivo com: o que faz, permissões e quando serão pedidas, o que depende de Linux/hardware, como importar
   (Quil > Importar, ou abrir o arquivo com o Quil), o que foi testado e o que NÃO foi.
9. **Correção pequena de um app já instalado:** em vez de reenviar o pacote inteiro, gere um `.quilpatch` com
   `node scripts/make-quilpatch.mjs <versão instalada> <versão corrigida> -o correcao.quilpatch` (aumente `version` no
   manifesto). O usuário aplica em Detalhes → Correção; os dados continuam, e o Desfazer volta o código (os dados só com `--migration`). Veja
   [references/quilpatch.md](references/quilpatch.md).

## Mapa: preciso de… → use → permissão → guia

| Necessidade | API | Permissão | Status | Guia |
|---|---|---|---|---|
| Arquivos do app / do usuário | `Quil.fs`, `Quil.files` | — / storage.files / storage.all | testado | [modules/files](references/modules/files.md) |
| Banco de dados | `Quil.sql` | — | testado | [databases/sqlite](references/databases/sqlite.md) |
| Busca semântica / RAG | `Quil.vector` | — | testado | [databases/vector](references/databases/vector.md) |
| HTTP sem CORS, streaming, downloads | `Quil.http`, `Quil.download` | network.* | testado | [networking/http](references/networking/http-download.md) |
| WebSocket, TCP/TLS, UDP, MQTT, mDNS | `Quil.ws/tcp/udp/mqtt/discovery` | network.* | testado/parcial | [networking/sockets](references/networking/sockets.md) |
| Servidor no celular (HTTP/HTTPS/WS) | `Quil.server` | network.server | testado | [networking/server](references/networking/server.md) |
| **Contas conectadas** (Google do aparelho, OAuth 2.0/OIDC; Drive, Gmail) sem o app ver tokens | `Quil.accounts`, `Quil.google.drive/gmail` | network.internet | OIDC local testado; Google não | [networking/accounts-oauth](references/networking/accounts-oauth.md) |
| **Link público sem Termux** (localhost.run, pinggy, serveo, seu SSH, Cloudflare no Linux) | `Quil.tunnel.start(porta, {provider})` | network.server + network.internet (+linux p/ cloudflare) | localhost.run testado | [networking/server](references/networking/server.md) |
| **SSH e SFTP nativos** (chave no cofre, chave do servidor conferida) | `Quil.ssh` (`engine: 'native'`) | network.* | testado contra OpenSSH | [runtimes/languages](references/runtimes/languages.md) |
| **Node.js nativo** (rápido, isolado, sem permissão; arquivos e `fetch` pela ponte) | `Quil.node` (`engine: 'native'`) | — (rede: network.*) | testado no emulador; só 64 bits | [runtimes/node-native](references/runtimes/node-native.md) |
| **Feedback e erros** (central local, .quilrepair para IA) | `Quil.feedback/errors/diagnostics`, `Quil.logs.write` | — | testado | [modules/feedback-errors](references/modules/feedback-errors.md) |
| **Tela inicial (launcher)**, apps instalados, papel de parede, sobre a tela de bloqueio, blocos rápidos | `Quil.launcher/wallpaper/lockscreen/tiles` | launcher, wallpaper, lockscreen, tiles | testado (escolha no Android não) | [modules/launcher-home](references/modules/launcher-home.md) |
| Comandos Android isolados | `Quil.shell` | shell.sandbox | testado | [runtimes/shell](references/runtimes/shell-and-wasm.md) |
| **Python nativo** (rápido, isolado, sem permissão; arquivos e HTTP pelo módulo `quil`) | `Quil.python` (`engine: 'native'`) | — (rede: network.*) | testado no emulador; só 64 bits | [runtimes/python-native](references/runtimes/python-native.md) |
| **Linux interno**: back-ends, pacotes, serviços, terminal (sem Termux) | `Quil.linux/packages/terminal` | linux (+network.internet) | testado | [runtimes/linux](references/runtimes/linux.md) |
| Python, Node, compiladores, Git, SSH, FFmpeg no Linux | `Quil.python/node/compiler/git/ssh/ffmpeg` | linux | testado (SSH, Rust, Go não) | [runtimes/languages](references/runtimes/languages.md) |
| Linux visível na rede, servidor SSH, rodar com o app fechado | `Quil.linux.expose`, `Quil.ssh.serverStart`, `Quil.background` | linux, network.server, background | testado no emulador | [runtimes/linux](references/runtimes/linux.md) |
| **Linux nativo do Quil** (Alpine próprio: bash, apk/pkg, compiladores, terminal real, serviços), sem Termux | `Quil.termux.run/internal`, `Quil.linux`, `Quil.packages`, `Quil.terminal` | termux em Permitir (+ confirmação do risco; rede: network.internet) | testado no emulador x86_64/x86; ARM não | [runtimes/termux](references/runtimes/termux.md) |
| **Central de controle**, notificações de outros apps, uso dos apps, acessos especiais, **widgets de outros apps**, papel de parede animado | `Quil.controlCenter`, `Quil.notificationListener`, `Quil.launcher.usage`, `Quil.access`, `Quil.appWidgets`, `Quil.wallpaper.live` | controlcenter, notifications.read, apps.usage, widgets.host, wallpaper | testado no emulador | [modules/launcher-home](references/modules/launcher-home.md) |
| **Sobre outros apps**: ilha (Dynamic Island), bolha, alça com central própria, filtro de cor, informações na tela; **tocar em outros apps** com roteiro | `Quil.overlay`, `Quil.touch` | overlay.elements, touch.outside | testado no emulador | [modules/outside](references/modules/outside.md) |
| **Jogos**: perfil de desempenho, controles com vibração, medição; provas de um emulador | `Quil.performance`, `navigator.getGamepads()`, `Quil.compat` | — | testado no emulador | [modules/performance-games](references/modules/performance-games.md) |
| Tela adaptativa, controles (gamepad), Android TV | `Quil.display`, `Quil.screen` | — | testado no emulador e na TV | [modules/display-tv](references/modules/display-tv.md) |
| **Tema do sistema** (Material You, modo escuro, CSS), **gestos**, **bloquear a tela** | `Quil.customization`, `Quil.lockscreen.lock` | — / lockscreen.lock | testado no emulador | [modules/customization](references/modules/customization.md) |
| **Modelo de linguagem no aparelho** (GGUF), GPU, perfil do aparelho | `Quil.llm`, `Quil.compute`, `Quil.hardware` | — | testado (GPU só no emulador) | [artificial-intelligence/llm-compute](references/artificial-intelligence/llm-compute.md) |
| IA (local ou nuvem), visão, voz | `Quil.ai`, `Quil.models`, `Quil.ocr/speech/tts` | conforme | testado (OCR; ONNX só em x86_64, ARM não validado); fala não validada | [artificial-intelligence](references/artificial-intelligence/ai.md) |
| Processar rápido sem máquina virtual: WASM isolado, Python, TypeScript, scripts agendados | `Quil.wasm/pyodide/ts/runtimes/scheduler` | — / schedule | testado | [runtimes/embedded](references/runtimes/embedded.md) |
| Câmera nativa, QR e código de barras | `Quil.camera.capture/scan/decode` | camera | testado (leitura ao vivo parcial) | [modules/device-features](references/modules/device-features.md) |
| Widgets, gravar a tela, dados de saúde, VPN, **realidade aumentada** (vitrine, cena three.js, WebXR) | `Quil.widgets`, `Quil.screen.record`, `Quil.health`, `Quil.vpn`, `Quil.ar` | widgets, screen.record, health.*, vpn, camera | testado; RA sem ARCore real | [modules/device-features](references/modules/device-features.md) |
| **Entrar com um perfil**, sem servidor nem conta Google | `Quil.login` | — | testado | [networking/accounts-oauth](references/networking/accounts-oauth.md) |
| **Ubuntu, Debian, Fedora, Arch completos** (apt, dnf, pacman) | `Quil.linux.distro` | termux em Permitir | Ubuntu e Alpine testados no emulador; ARM não | [runtimes/linux](references/runtimes/linux.md) |
| **Criar uma linguagem ou um motor** que outros apps usam, ser a **tela do Quil**, **continuar em outro aparelho** | `Quil.forge`, `Quil.interface`, `Quil.session` | — / interface / — | testado no emulador | [modules/platform](references/modules/platform.md) |
| Cripto, biometria, segredos | `Quil.crypto/auth/secrets` | — | testado | [modules/security-tools](references/modules/security-tools.md) |
| Compactados (zip, 7z, rar, tar…), backup | `Quil.archive/backup` | — | testado | [modules/archive-backup](references/modules/archive-backup.md) |
| Localização, contatos, agenda | `Quil.location/contacts/calendar` | location, contacts.*, calendar.* | testado | [modules/personal-data](references/modules/personal-data.md) |
| Notificações, agendamentos, segundo plano, eventos, IPC, sistema | `Quil.notifications/scheduler/background/events/ipc/system/share/print/screen/device` | conforme | testado/parcial | [modules/android](references/modules/android.md) |
| Usar a ferramenta de outro app (OCR de um app de leitura, por exemplo) ou oferecer ferramentas: `quil.exports.json` | `Quil.nexus.list/invoke/choose/watch/exports` | nexus (o provedor declara as suas em `permissions`) | implementado; confira `Quil.capabilities()` | [modules/nexus](references/modules/nexus.md) |
| Um programa de fora (IA no computador) criando, testando e corrigindo apps no aparelho, por **MCP** | nenhuma: a pessoa liga em Ajustes | — | testado no emulador | [modules/external-agents](references/modules/external-agents.md) |
| Fotos, vídeo, PDF, galeria | `Quil.media/camera` | camera, storage.files | testado | [modules/media](references/modules/media.md) |
| Sensores | `Quil.sensors` | sensors* | testado | [hardware/sensors](references/hardware/sensors.md) |
| Bluetooth BLE e serial | `Quil.bluetooth` | bluetooth | BLE testado (periférico virtual); serial não validada | [hardware/bluetooth](references/hardware/bluetooth.md) |
| USB, serial (Arduino/ESP32), Modbus | `Quil.usb/serial` | usb | não validado | [hardware/usb-serial](references/hardware/usb-serial.md) |
| NFC, MIDI | `Quil.nfc/midi` | nfc / midi | NFC não validado; MIDI testado virtual | [hardware/nfc-midi](references/hardware/nfc-midi.md) |
| Impressora térmica, câmera/áudio ao vivo | `Quil.escpos`, getUserMedia | conforme | parcial | [hardware/printers-media](references/hardware/printers-camera-audio.md) |

Todas as permissões: [references/permissions.md](references/permissions.md) · erros: [references/errors.md](references/errors.md) ·
ambiente e arquitetura: [references/architecture.md](references/architecture.md) · segurança: [references/security.md](references/security.md) ·
compatibilidade: [references/compatibility.md](references/compatibility.md) · ideias de apps: [references/app-catalog.md](references/app-catalog.md).

## Esqueleto mínimo

```html
<!doctype html>
<html lang="pt-BR">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>Meu App</title>
<script type="quil+json">
{ "id": "com.exemplo.meu-app", "name": "Meu App", "version": "1.0.0", "minQuil": "3.0.0",
  "description": "O que o app faz em uma frase.", "permissions": ["storage.files"] }
</script>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  body { margin: 0; min-height: 100vh; min-height: 100dvh; background: #10131b; color: #e6e8ef; font: 1rem/1.5 system-ui, sans-serif;
    padding: max(16px, env(safe-area-inset-top)) max(16px, env(safe-area-inset-right)) max(16px, env(safe-area-inset-bottom)) max(16px, env(safe-area-inset-left)); }
  :focus-visible { outline: 3px solid #7aa2ff; outline-offset: 2px; }
  button { font: inherit; min-height: 48px; padding: 0 16px; border-radius: 12px; border: 1px solid #3a4052; background: #1a1e29; color: inherit; }
</style>
</head>
<body>
<main>
  <h1>Meu App</h1>
  <button id="go">Exportar</button>
  <p id="msg" role="status"></p>
</main>
<script>
(function () {
  const msg = (t) => { document.getElementById('msg').textContent = t; };
  document.getElementById('go').onclick = async () => {
    if (!window.Quil) return msg('Abra este arquivo no Quil.');
    try {
      const r = await Quil.files.save(JSON.stringify({ ok: true }), { name: 'dados.json', mime: 'application/json' });
      msg('Salvo em ' + r.path);
    } catch (e) {
      msg(e.code === 'permission_denied' ? 'Permita "Arquivos" nos detalhes do app.' : e.code === 'cancelled' ? 'Cancelado.' : e.message);
    }
  };
})();
</script>
</body>
</html>
```

Use `Quil.version` (a versão do SDK injetado) e `"minQuil": "3.0.0"` para módulos da 3.0, `"3.5.0"` para os marcados (3.5.0),
`"4.0.0"` para o Linux interno e os marcados (4.0.0), `"4.1.0"` para porta do Linux na rede,
SSH no Linux interno e `afterClose`, `"4.2.0"` para `Quil.git.removeCredentials`, `"4.3.0"` para o Python nativo
(`Quil.python` com `engine: 'native'`, `spawn`, `engines`), `"4.4.0"` para Node nativo, SSH/SFTP nativos, link público
sem Termux, Feedback e Erros, launcher, papel de parede, tela de bloqueio e blocos rápidos, `"4.5.0"` para o Termux
interno (sem o app Termux), `Quil.display`, `Quil.controlCenter`, `Quil.notificationListener`, `Quil.access`,
`Quil.appWidgets`, `Quil.launcher.usage` e o papel de parede com recorte, prévia e animado, `"4.5.1"` para
`Quil.customization` e `Quil.lockscreen.lock`. Daí em diante cada guia marca a versão ao lado do recurso; `"4.13.0"` para controles pela
`navigator.getGamepads()`, RAR e 7z, voz offline própria, `Quil.performance` e `Quil.compat`.

O Quil roda do Android 8 em diante, em processadores de 32 e 64 bits: não presuma versão nem arquitetura. O que muda
nos aparelhos antigos está em [references/compatibility.md](references/compatibility.md).
