<!-- ===== arquivo: quil-app-builder/SKILL.md ===== -->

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


<!-- ===== arquivo: quil-app-builder/references/manifest.md ===== -->

# Formatos e manifesto

## Arquivo único (`.html`)
UTF-8, até 64 MB, imagens em `data:`/SVG. Manifesto em `<script type="quil+json">` no `<head>`.

## Pacote `.quil` (zip; `.zip` também é aceito)
- Todos os arquivos do app. Na raiz (ou numa pasta única, que o Quil remove): `index.html` e opcionalmente `quil.json`.
- Sem `index.html`: usa o único `.html` da raiz, senão exige `entry`.
- Limites: zip até 1 GB, 1 GB descompactado, 512 MB por arquivo, 20 000 arquivos, nomes UTF-8. `..`, caminho absoluto ou
  nome repetido (mesmo só na caixa) recusam o pacote. `__MACOSX`, `.DS_Store`, `Thumbs.db` são ignorados.
- Nada dentro do pacote é executado na importação e nenhuma permissão é concedida sozinha.

```
python scripts/pack.py pasta-do-app meu-app.quil
```

## Campos do manifesto

quil.json:
```json
{
  "id": "com.exemplo.estoque",
  "name": "Estoque",
  "version": "1.2.0",
  "description": "Controle de estoque com leitor Bluetooth.",
  "entry": "index.html",
  "minQuil": "3.0.0",
  "permissions": ["storage.files", "bluetooth", "network.server"],
  "requires": { "android": 29, "features": ["bluetoothLe"], "memoryMb": 2048, "storageMb": 200 },
  "optional": ["nfc"],
  "developer": { "name": "Fulano", "url": "https://exemplo.com" },
  "created": "2026-03-01T12:00:00Z",
  "display": "immersive",
  "zoom": "fixed",
  "runtimes": ["pyodide"],
  "dependencies": [{ "name": "chart.js", "version": "4.4.1", "path": "vendor/chart.umd.js", "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", "license": "MIT" }],
  "termuxPackages": ["python"]
}
```

| Campo | Obrigatório | Regra |
|---|---|---|
| `id` | sim | 2–64 de `a-z 0-9 . _ -`; mantém-se entre versões (é o que identifica atualização) |
| `name` | sim | 1–40 caracteres |
| `version` | sim | até 24 de `A-Z a-z 0-9 . _ + -` |
| `description` | não | até 200 caracteres |
| `icon` | não | `data:image/png;base64,…` (PNG/JPEG/WebP até 512 KB); em pacote, `icon.png` na raiz também vale |
| `entry` | não | `.html` relativo dentro do pacote |
| `permissions` | não | ids de [permissions.md](permissions.md) (máx. 64). Declarar NÃO concede |
| `minQuil` | não | versão mínima do Quil (`"3.0.0"`); versões antigas recusam a instalação |
| `requires.android` | não | nível de API mínimo |
| `requires.abis` | não | ex.: `["arm64-v8a"]` |
| `requires.features` | não | `bluetooth, bluetoothLe, usbHost, nfc, midi, camera, flash, microphone, gps, telephony, fingerprint, ar, vulkan, termux` — faltando, a instalação é bloqueada (`termux` só avisa) |
| `requires.memoryMb` / `storageMb` | não | recomendação (avisa) |
| `optional` | não | mesmos nomes; só avisa quando falta |
| `developer` | não | texto ou `{name, url}`; informativo (quem identifica o autor é a assinatura) |
| `created` | não | quando o autor criou o app: data **e hora com fuso** (`2026-03-01T12:00:00Z` ou `…-03:00`). Data sem hora, sem fuso, antes de 1990 ou no futuro é ignorada com aviso. É uma **declaração**, não prova de autoria; sem ela o Quil mostra "desconhecida" e nunca a inventa (a data dos arquivos do zip também não conta). Datas da primeira instalação e da última atualização o Quil mesmo registra |
| `display` | não | (4.8.0) `"standard"` (barras do sistema à vista) ou `"immersive"` (padrão desde a 4.12.0, salvo se o usuário mudar em Ajustes; abre em tela cheia ANTES do primeiro desenho, sem piscar; passe o dedo na borda para ver as barras; o ícone "Sair da tela cheia" some sozinho após 4 s, e o usuário pode fixá-lo ou escondê-lo). É uma **declaração**: o usuário vence o app (Detalhes → Janela: "Sempre" / "Nunca"). Valor desconhecido é ignorado com aviso. `Quil.screen.immersive(on)` continua valendo como pedido em tempo de execução |
| `zoom` | não | (4.8.0) `"fixed"` (padrão: pinçar ou tocar duas vezes não muda a escala da página) ou `"page"` (libera o zoom da página inteira, mesmo com `user-scalable=no`). Quase sempre deixe o padrão e marque só o componente: `data-quil-zoom` ou `Quil.zoom.attach(el)`. O usuário pode liberar o zoom da página em Detalhes (acessibilidade) |
| `legacy` | não | (4.12.0) `true` para site antigo: devolve APIs retiradas dos navegadores (WebSQL, `attachEvent`, prefixos `webkit`/`moz`, eventos de mutação, `applicationCache`, Cordova básico), abre com largura de computador e carrega Flash com o runtime `ruffle`. Não use em app novo |
| `threads` | não | (4.12.0) `true` pede `SharedArrayBuffer`/WASM com várias threads só para este app. Depende do WebView: teste `self.crossOriginIsolated` e tenha o caminho sem threads |
| `shortcuts` | não | (4.12.0) até 6 atalhos: `[{"id": "nova", "name": "Nova nota", "url": "nova.html"}]`. Sem `url`, o app recebe `shortcut:nova` em `Quil.app.onLaunch` |
| `share` | não | (4.12.0) o app aparece no menu Compartilhar do Android: `{"accept": ["image/*", "application/pdf"], "text": true}`; o conteúdo chega em `Quil.app.shared()` |
| `languages` | não | (4.12.0) linguagens de programação que este app oferece aos outros: veja [modules/platform](modules/platform.md) |
| `engines` | não | (4.12.0) até 12 motores (jogo, simulação, som) que este app oferece aos outros: veja [modules/platform](modules/platform.md) |
| `runtimes` | não | runtimes embutidos a liberar: `pyodide`, `typescript`, e desde a 4.12.0 `ruffle` (Flash), `react` (18.3.1) e `abridor` (.bat, DOS e imagens de disco), e desde a 4.13.0 `windows` (Boxedwine) e `dos` (DOSBox-X), usados pelos programas que a pessoa importa (3.5.0; sem declarar, não carregam). Versão exigida: `"pyodide@314.0.8"` (diferente bloqueia). Outros nomes: informativos |
| `dependencies` | não | (3.5.0) até 500: `name`, `version`, `path` (arquivo do pacote), `sha256` (do próprio arquivo: o exemplo acima é fictício), `license`. Arquivo que não confere recusa o pacote; a lista aparece em Detalhes |
| `termuxPackages` | não | informativo |

Campos desconhecidos são ignorados (manifestos antigos continuam válidos).

**Site com `manifest.webmanifest` (PWA) ou miniapp W3C**: o .zip importa direto (4.12.0). Nome, ícone, cores, `display`, `start_url`, `shortcuts` e
`share_target` viram os campos acima; um `quil.json` no pacote sempre vence.

## Assinatura (opcional, só pacotes)

```
node scripts/sign.mjs keygen minha-chave.pem        # uma vez; guarde fora do app
node scripts/sign.mjs sign pasta-do-app --key minha-chave.pem
python scripts/pack.py pasta-do-app meu-app.quil
```
O Quil confere cada arquivo (`quil.sig.json`, ECDSA P-256). Pacote adulterado é recusado; numa atualização com outra chave
(ou sem assinatura) o usuário é avisado.

## Atualizações
Mesmo `id` → o Quil oferece **atualizar** (os dados continuam; a versão anterior, com os dados, fica guardada em
Detalhes → Versões anteriores, até 5). Versione seu esquema (`PRAGMA user_version`) e migre.
Permissões negadas continuam negadas.


<!-- ===== arquivo: quil-app-builder/references/permissions.md ===== -->

# Permissões (ids exatos para o manifesto)

Declarar não concede: o usuário decide (Permitir / Perguntar / Negar). Gerado a partir do código do Quil.

## Arquivos

| id | nome | risco | o que concede |
|---|---|---|---|
| `storage.files` | Arquivos (seletor) | médio | Abrir arquivos que você escolher no seletor do Android, salvar arquivos (pasta Download/<app> ou onde você escolher) e baixar arquivos. |
| `storage.all` | Todos os arquivos do aparelho | alto | Ler, criar, alterar e apagar QUALQUER arquivo do armazenamento compartilhado (fotos, downloads, documentos, pastas de outros apps que o Android permita). Exige liberar "Acesso a todos os arquivos" para o Quil no Android. Um app mal-intencionado pode apagar ou copiar seus arquivos. |

## Rede e servidores

| id | nome | risco | o que concede |
|---|---|---|---|
| `network.internet` | Internet | médio | Carregar páginas, scripts, imagens e dados da internet (inclui Cloudflare Workers, Pages, R2 e D1), WebSocket e sockets para a internet, downloads grandes, inclusive pela rede nativa do Quil, que ignora as restrições de CORS dos sites. Sem esta permissão o Quil bloqueia esses acessos, mas no WebView NÃO o WebRTC (chamadas diretas) nem a conexão antecipada do navegador: um app ainda pode enviar dados por elas. O modo offline estrito, nos detalhes do app, fecha tudo. |
| `network.local` | Rede local | alto | Conversar com aparelhos da sua rede Wi-Fi (roteador, NAS, servidores locais, Tailscale) por HTTP, WebSocket, TCP e UDP, e descobrir serviços (mDNS). Aceita http puro só aqui. Não inclui o próprio aparelho (localhost). Atenção: com Internet também ligada, a página já pode alcançar dispositivos locais com HTTPS válido. |
| `network.loopback` | Serviços deste aparelho (localhost) | alto | Conectar a programas que rodam NESTE aparelho (127.0.0.1): servidores do Linux do Quil (terminal, Jupyter, IA local), e também de QUALQUER outro app que abra uma porta local confiando que só o próprio aparelho acessa. |
| `network.server` | Servidor no seu aparelho | alto | Abrir uma porta no aparelho e responder a outros dispositivos da rede (site, API, banco de dados, controle remoto, WebSocket, HTTPS). Qualquer pessoa na mesma rede (ou no hotspot) poderá tentar acessar. Mantém o Quil rodando em segundo plano com notificação fixa. |
| `vpn` | VPN (WireGuard) | alto | Ligar uma VPN com a configuração fornecida pelo app. Ela pode encaminhar o tráfego deste aparelho pelo servidor escolhido; quem controla o servidor vê para onde você se conecta. O Android pede autorização. |

## Linux e execução de comandos

| id | nome | risco | o que concede |
|---|---|---|---|
| `linux` | Linux isolado (máquina virtual) | médio | Rodar um Linux completo (Alpine, 32 bits) numa máquina virtual DENTRO deste app: Bash, Python, compiladores, FFmpeg, servidores e instalação de pacotes. Os arquivos do Linux ficam no espaço deste app, separados dos outros apps. A rede do Linux só funciona com as permissões de rede do app. Consome bastante memória, processador e bateria. |
| `termux` | Linux nativo | alto | Executar QUALQUER programa num Linux do próprio Quil: Python, Node.js, Git, SSH, compiladores, FFmpeg, instalar pacotes e abrir servidores. Não precisa do app Termux nem de internet para começar. Com o Modo de código confiável desligado (padrão), roda na máquina virtual isolada do Quil. Ligado (em Ajustes, só por você), roda no Linux nativo, muito mais rápido, com a pasta e a confirmação de cada app. Em aparelhos com Linux 5.19 ou mais novo, o próprio sistema impede o programa de abrir os dados dos outros apps do Quil; nos demais, um programa mal-intencionado poderia lê-los. Só permita a apps em que você confia. |
| `shell.sandbox` | Comandos isolados (shell) | baixo | Rodar comandos do Android (sh e utilitários) num processo ISOLADO pelo próprio sistema: sem acesso aos seus arquivos, aos dados do Quil, aos dados de outros apps nem à rede. Como em qualquer processo isolado do Android, ele enxerga o nome e os argumentos dos programas que outros comandos isolados estejam rodando naquele momento. Pode gastar processador e bateria. |
| `accelerator` | Aceleração de modelos (NPU/GPU) | alto | Rodar modelos de IA (.onnx) no NNAPI do Android para usar a NPU, o DSP ou a GPU do aparelho. Isso exige um processo SEM isolamento, com a identidade do Quil: um modelo malformado que explore uma falha do leitor do ONNX Runtime poderia ler dados dos outros apps do Quil. Sem esta permissão os modelos rodam isolados, só na CPU (inclusive com XNNPACK). Só permita a apps em que você confia totalmente. |

## Hardware

| id | nome | risco | o que concede |
|---|---|---|---|
| `bluetooth` | Bluetooth | alto | Procurar aparelhos Bluetooth por perto, conectar e trocar dados (BLE e Bluetooth clássico/serial). |
| `usb` | USB e serial | alto | Falar com aparelhos ligados por cabo USB/OTG (Arduino, ESP32, adaptadores seriais, equipamentos). O Android ainda pede autorização por aparelho. |
| `nfc` | NFC | médio | Ler e gravar etiquetas NFC encostadas no aparelho enquanto o app está na tela. |
| `midi` | MIDI | baixo | Enviar e receber mensagens de instrumentos e controladores MIDI (USB, Bluetooth ou virtuais). |
| `camera` | Câmera | alto | Usar a câmera do aparelho (imagem, vídeo, leitura de QR). |
| `microphone` | Microfone | alto | Gravar áudio pelo microfone e reconhecer fala. |
| `sensors` | Sensores de movimento e ambiente | médio | Acelerômetro, giroscópio, magnetômetro, luz, proximidade, pressão, umidade, temperatura e rotação. Taxas altas (até 200 Hz) permitidas. |

## Dados pessoais

| id | nome | risco | o que concede |
|---|---|---|---|
| `location` | Localização | alto | Saber onde você está (GPS), inclusive acompanhar o trajeto enquanto o app está aberto. |
| `contacts.read` | Ler contatos | alto | Ver nomes, telefones e e-mails da sua agenda. |
| `contacts.write` | Criar e alterar contatos | alto | Adicionar contatos à sua agenda (e ler para isso). |
| `calendar.read` | Ler agenda (calendário) | alto | Ver seus calendários e compromissos. |
| `calendar.write` | Criar e alterar compromissos | alto | Criar, alterar e apagar compromissos no seu calendário. |
| `sensors.body` | Sensores do corpo | alto | Batimentos cardíacos e outros sensores de saúde do aparelho. |
| `sensors.activity` | Passos e atividade física | médio | Contador de passos e detector de passos. |
| `health.read` | Ler dados de saúde | alto | Ler do Conexão Saúde (Health Connect) os tipos que você autorizar no Android: passos, batimentos, exercícios, peso, distância. |
| `health.write` | Gravar dados de saúde | alto | Criar registros no Conexão Saúde (passos, batimentos, exercícios, peso, distância). |
| `notifications.read` | Ler notificações de outros apps | alto | Ver as notificações de TODOS os apps do aparelho (de quem é, título e texto) e dispensá-las. Exige liberar "Acesso a notificações" para o Quil no Android. Notificações podem conter mensagens, códigos de verificação e dados pessoais. |
| `apps.usage` | Uso dos apps | alto | Saber quais apps você usou e por quanto tempo (para telas iniciais mostrarem recentes e mais usados). Exige liberar "Acesso ao uso" para o Quil no Android. |

## Aparelho e sistema

| id | nome | risco | o que concede |
|---|---|---|---|
| `screen.record` | Gravar a tela | alto | Gravar em vídeo a tela do aparelho, inclusive o que outros apps mostrarem. O Android pede autorização a cada gravação e uma notificação fica visível enquanto grava. Telas protegidas aparecem em preto. |
| `widgets` | Widgets na tela inicial | baixo | Mostrar informações deste app num widget da tela inicial (visíveis a quem olhar o aparelho). |
| `clipboard` | Área de transferência | médio | Ler e escrever o que você copiou (senhas copiadas podem aparecer). |
| `notifications` | Notificações | baixo | Mostrar notificações (limite de 10 por minuto); junto com "Lembretes agendados", também com o app fechado. O nome do app aparece em cada uma. |
| `schedule` | Lembretes agendados | médio | Agendar notificações para horas futuras, mesmo com o app fechado (o Android pode atrasar alguns minutos). |
| `ipc` | Conversar com outros apps do Quil | médio | Trocar mensagens com outros apps do Quil que também tenham esta permissão e estejam abertos. |
| `nexus` | Usar ferramentas de outros apps | médio | Pedir a outros apps do Quil que executem as ferramentas que eles declaram em quil.exports.json (ex.: reconhecer texto numa imagem). Você escolhe qual app atende cada ferramenta; ela recebe só o que este app enviar naquela chamada e nada mais. Uma ferramenta que usa a internet só roda com o seu aceite quando este app não tem rede. |
| `background` | Segundo plano | médio | Manter o app rodando com o Quil quando você sai dele (aparece uma notificação fixa com o botão Parar). Gasta bateria. Fechar o app o encerra, a menos que ele peça e você confirme que continue rodando fechado. |
| `overlay` | Tela flutuante | alto | Permitir que VOCÊ abra o app numa janela flutuante sobre outros apps (botão nos detalhes). Exige liberar "Exibir sobre outros apps" para o Quil no Android. |
| `overlay.elements` | Elementos sobre outros apps | alto | Mostrar, por conta própria, elementos sobre outros apps: ilha no topo, bolha, alça na borda, painel, filtro de cor e informações na tela. Uma notificação fixa diz quais apps estão fazendo isso, com o botão Parar. Exige liberar "Exibir sobre outros apps" para o Quil no Android. |
| `touch.outside` | Tocar na tela fora do Quil | alto | Executar roteiros de toques, gestos e textos em outros apps. Cada roteiro só começa quando VOCÊ aperta Iniciar num painel do Quil, fica no app que você escolheu e para com um toque em Parar ou ao bloquear a tela. Não atua em senhas, bancos, pagamentos, instalação de apps nem nas Configurações. Exige ligar o serviço "Quil: toques fora do app" na acessibilidade do Android. |
| `interface` | Ser a interface do Quil | alto | Ver a lista dos seus apps do Quil (nomes, ícones, pastas e datas), abri-los, organizá-los e, se VOCÊ aceitar, ser a tela que abre pelo ícone do Quil. Não vê os dados dos outros apps nem muda permissões. Para voltar: segure o ícone do Quil e toque em Interface original. |
| `launcher` | Tela inicial e apps instalados | alto | Ver a lista de apps instalados no aparelho (ela revela o que você usa), abri-los e, se VOCÊ escolher, ser a tela inicial do Android (botão Início). Para voltar ao launcher de antes: Configurações do Android > Apps padrão > Tela inicial. |
| `wallpaper` | Papel de parede | baixo | Trocar o papel de parede da tela inicial e da tela de bloqueio. |
| `lockscreen` | Aparecer sobre a tela de bloqueio | alto | Mostrar este app por cima da tela de bloqueio sem desbloquear (relógio, alarme, painel de casa). Quem pegar o aparelho bloqueado verá o que o app mostrar. O app NÃO substitui a tela de bloqueio do Android e não desbloqueia o aparelho. |
| `tiles` | Blocos nas configurações rápidas | baixo | Pôr até 3 blocos do app nas configurações rápidas (a cortina do Android). Você escolhe adicioná-los; o toque abre o app. |
| `controlcenter` | Central de controle | médio | Ver e mudar o volume, a lanterna, o brilho da tela (com o acesso especial "Alterar configurações do sistema" dado ao Quil) e o modo Não Perturbe (com o acesso a "Não perturbe"); controlar a mídia que toca em outros apps (com o acesso a notificações); abrir os painéis de Wi-Fi, internet, NFC e volume do Android. |
| `widgets.host` | Widgets de outros apps | alto | Mostrar dentro deste app widgets de outros apps instalados (relógio, agenda, e-mail, música...), como numa tela inicial. O widget mostra o que mostraria na tela inicial (pode incluir mensagens e compromissos). O Android pede a sua autorização para cada widget. |
| `lockscreen.lock` | Bloquear a tela | médio | Apagar a tela e bloquear o aparelho na hora, como o botão liga/desliga (por exemplo, dois toques numa tela inicial). Exige ativar o Quil como administrador do aparelho só com a política "bloquear a tela": com ela o Quil não apaga dados, não muda a senha e não vê nada. Depois do bloqueio, o Android pode pedir o PIN em vez da digital. |


<!-- ===== arquivo: quil-app-builder/references/architecture.md ===== -->

# Ambiente de execução e arquitetura

## O que roda onde

| Camada | O que é | Isolamento |
|---|---|---|
| Página do app | HTML/CSS/JS/WASM no Android WebView | origem própria `https://<id-aleatório>.invalid`; dados web só dele |
| Ponte `window.Quil` | mensagens para o Kotlin do Quil | permissão conferida no Kotlin a cada chamada; o app não diz quem é |
| Módulos nativos | Kotlin no processo do Quil | agem só dentro do que a permissão cobre |
| `Quil.shell` | processo `isolatedProcess` do Android | sem arquivos, sem rede, sem dados; morto ao terminar |
| `Quil.python` / `Quil.node` (motor `native`), `Quil.models` (ONNX), `Quil.llm`, `Quil.compute` (Vulkan, OpenGL ES, OpenCL), WASM | processos `isolatedProcess` próprios (Python e Node só em 64 bits) | só a pasta do app e a rede que a permissão cobre, pela ponte; um travamento derruba só aquele processo. A sonda de aceleradores (NNAPI) roda no processo `:acel` (não isolado; só com o modelo de teste do Quil) |
| Linux, máquina virtual (`Quil.linux` etc., permissão `linux`) | v86 + Alpine de 32 bits **dentro da página** | isolada como a página; disco e rede só pela ponte. `Quil.termux.*` e `Quil.python` caem aqui quando o Modo de código confiável está desligado: um app que pede `termux` declara também `linux`, senão a pergunta avisa que ele não disse que usaria |
| Linux nativo (permissão `termux`; só com o **Modo de código confiável** ligado pelo usuário em Ajustes) | Alpine próprio do Quil por proot, sem nada do Termux (4.13.0) | sistema e `$HOME` próprios de cada app e confirmação do risco; o núcleo do Android (Landlock) impede de ler o Quil e os outros apps em Linux 5.19 ou mais novo; antes disso, só o proot, que não é proteção |
| App em modo offline estrito | processo `:selado` com filtro do kernel (seccomp) | nenhum socket de rede nem `connect()` (medido: 0 pacotes) |

Binários gravados no armazenamento do app não podem ser executados diretamente num app com targetSdk 29+ (restrição
W^X do Android). O Linux nativo funciona porque o proot é empacotado como biblioteca e abre os programas por meio do seu
carregador; por isso ele só existe com o Modo de código confiável (veja `barrier` em runtimes/termux.md). Para código não
confiável ou gerado na hora, use os motores isolados.

## Ambiente da página

- WebView (Chromium), contexto seguro: `crypto.subtle`, `getUserMedia`, Service Worker, módulos ES, IndexedDB, OPFS, Cache.
- Arquivos do pacote em `https://<id>.invalid/…` com MIME certo e `Range`; rotas sem extensão caem no `index.html`.
- Dados do app privado (Quil.fs) também em `/_quil/data/…`.
- `100vh/100dvh` funcionam; margens do sistema e teclado são tratados; botão Voltar usa o histórico (sem histórico, fecha).
- Links externos só com toque (ou `Quil.system.openUrl`); `window.open` retorna `null`; `alert/confirm/prompt` funcionam.
- **Desde a 4.12.0 o código padrão da Web funciona** onde o WebView não tem a API: o Quil a completa e pede a permissão no
  primeiro uso (o manifesto precisa declará-la): `navigator.share`/`canShare`, `Notification`, `navigator.getGamepads` e os
  eventos `gamepadconnected`, `navigator.mediaSession` (player na notificação e no fone), `showOpenFilePicker`,
  `showSaveFilePicker`, `showDirectoryPicker`, `navigator.wakeLock`, `screen.orientation.lock`, Web Serial, Web Bluetooth e
  WebXR (`immersive-ar`). Vale igual nos dois motores (WebView e GeckoView, 4.13.0). Num Quil anterior elas não existem: use o módulo `Quil.*` ou `minQuil: "4.12.0"`.
- Não existem: WebUSB cru (use `Quil.usb`), Web MIDI (use `Quil.midi`), WebHID, Background Sync e Push de servidor.
- `SharedArrayBuffer` e WASM com threads: só com `"threads": true` no manifesto **e** um WebView que aceite isolar a origem.
  Teste `self.crossOriginIsolated` e tenha sempre o caminho sem threads (medido: funciona no WebView 159 e não existe no 145).
- WebGL 2 exige OpenGL ES 3 no aparelho. Nos antigos `getContext('webgl2')` devolve `null`: caia para `webgl` ou para canvas 2D, sem supor que existe.
- Disponíveis: WebGL, WebAudio, MediaRecorder, DeviceMotion, `navigator.geolocation`. WebGPU: detecte antes de usar. Leitor de código de barras que age como teclado digita direto num campo.

## Ciclo de vida

- Tudo o que fica aberto (sockets, servidor, sensores, downloads, shell, Bluetooth…) é um **canal** (`sid`): fecha ao fechar
  o app, ao recarregar a página e **quando a permissão é revogada** (evento `stream.revoked`).
- Máx. 64 canais por app. Máx. 64 chamadas simultâneas à ponte.
- Atualizar o app aberto recarrega a tela com o código novo.
- Em segundo plano só continua com `background`, servidor aberto ou download com `background` permitido; temporizadores
  de páginas ocultas são desacelerados. Fechar o app encerra tudo, a menos que o usuário tenha confirmado
  `keepAlive(true, {afterClose: true})`. Para "daqui a horas", use `Quil.scheduler`.

## Padrões de arquitetura

- **Offline puro:** UI + `Quil.sql`/`Quil.fs`, sem permissões.
- **Cliente de nuvem:** `network.internet` + `Quil.http`; token do usuário em `Quil.secrets`.
- **Rede local / IoT:** `network.local`: REST, WebSocket, TCP (impressora 9100, Modbus TCP), UDP (Wake-on-LAN, Art-Net),
  MQTT, mDNS.
- **Nuvem no celular:** `Quil.server` serve o front-end do pacote (`root: '@app'`) + API sobre `Quil.sql`; outros aparelhos
  do Wi-Fi usam o navegador. HTTPS com `tls: true` (mostre a impressão digital).
- **Computação pesada:** Python e Node nativos (`Quil.python`/`Quil.node`, motor `native`), WASM na página (Pyodide,
  onnxruntime-web, transformers.js), `Quil.llm`; Linux interno para pacotes.
- **Automação:** `Quil.scheduler` (notificação, script JS, Python ou Node nativos), `Quil.events`, serviços do Linux interno.


<!-- ===== arquivo: quil-app-builder/references/limitations.md ===== -->

# Limites (diga ao usuário ANTES se o pedido bater aqui)

## Não implementado nesta versão (com alternativa)
| Pedido | Situação | Alternativa |
|---|---|---|
| Compiladores, pacotes pip e npm na velocidade nativa do aparelho | só com o **Linux nativo** (permissão `termux`, com o Modo de código confiável ligado pelo usuário em Ajustes; medido no emulador: clang compila e roda C em 6 s). A máquina virtual é emulada e bem mais lenta; os motores Python e Node nativos isolados só têm a biblioteca padrão | peça o Modo de código confiável ao usuário, ou Python e Node nativos (`engine: 'native'`), `Quil.wasm`/`Quil.pyodide`; máquina virtual para pacotes e ferramentas |
| Python e Node nativos em aparelhos de 32 bits | não (as compilações para Android usadas são só 64 bits; medido num Android 8 de 32 bits, onde o Linux do Quil funciona) | `Quil.pyodide`, `engine: 'linux'` ou `apk add python3 nodejs` no Linux do Quil |
| Substituir a central de controle (cortina) ou a tela de bloqueio segura | o Android não permite a nenhum app comum | `Quil.tiles`, `Quil.lockscreen.show`, `Quil.launcher` (tela inicial), `Quil.wallpaper` |
| Python/Node agendados longos | até 3 min por disparo (o Android limita trabalho com o app fechado) | divida em disparos; `Quil.background.keepAlive(true, {afterClose: true})` |
| Linux de 64 bits, SSE4/AVX, vários núcleos, CMake do Alpine | o emulador é um PC de 32 bits | `make`/`samu`; código portável |
| apt/Debian/Ubuntu na **máquina virtual** | a máquina virtual é Alpine (apk). No Linux **nativo** (permissão `termux` e Modo de código confiável) há distribuições completas desde a 4.12.0: `Quil.linux.distro('ubuntu')`, com o apt de verdade | `Quil.packages` traduz os nomes na máquina virtual |
| Link público com endereço fixo | os provedores sem conta trocam o endereço a cada conexão | `Quil.tunnel` com `provider: 'ssh'` num servidor seu |
| Servidor que volta sozinho depois de reiniciar o aparelho | não | o usuário reabre o app |
| PTY no shell isolado | exigiria código nativo | `Quil.terminal` (permissão linux) |
| Esconder de outros comandos isolados os argumentos de programas externos | o Android não permite | segredos por `stdin`, usados em comandos internos do `sh` |
| NPU, DSP/Hexagon, QNN, Vulkan, OpenCL, NNAPI | **Vulkan** (GLSL/SPIR-V) e **OpenGL ES** em processo isolado: implementados e testados no emulador. **OpenCL** por dlopen: o emulador não tem, só o "indisponível" foi testado. **NNAPI** lista os aceleradores e só conta "executou" quando um modelo de teste rodou e conferiu (no emulador, só a referência em CPU). **QNN/Hexagon (Qualcomm), ENN (Samsung) e NeuroPilot (MediaTek) não são usados** (o Quil só vê se as bibliotecas existem). Nada disso foi validado num celular | `Quil.compute.route()` e `Quil.compute.accelerators()`; `Quil.llm` com `{ gpu: 'auto' }`; `Quil.models` (CPU) |
| Modelos de linguagem acima de 1 GB em aparelhos de 32 bits | não (memória do processo); até 1 GB não foi testado | modelo menor ou servidor via `Quil.ai` |
| Bloquear o WebRTC com a internet negada (WebView comum) | o WebView não oferece como | **modo offline estrito** (V5): o kernel isola o processo; apps sem permissão de rede nascem estritos |
| `Quil.models` (ONNX) garantido em celular ARM | **não validado**: no tradutor ARM do emulador a biblioteca derruba o processo ao carregar | trate `sandbox_error`; tenha outro caminho (WASM, `Quil.llm`, servidor) |
| Docker, KVM, root | Android não permite | servidor remoto via SSH |
| Código não confiável no Linux nativo | o proot não isola; desde a 4.13.0 o núcleo do Android separa os apps (`status().internal.barrier === 'kernel'`), mas só em aparelhos com Linux 5.19 ou mais novo | para código não confiável use a máquina virtual ou os motores isolados |
| Pré-visualização de câmera nativa dentro da página, AudioRecord cru | não | `Quil.camera.capture/scan` (tela própria); getUserMedia, Web Audio |
| RA com a precisão do ARCore em aparelho sem ARCore | `Quil.ar` (4.12.0) cai sozinho para câmera + sensores (o chão é estimado, os objetos escorregam um pouco) ou 3D sem câmera; ARCore num aparelho real não foi testado | mostre `session.mode` e não prometa medida exata fora do ARCore |
| Conexão Saúde no Android 13 ou anterior | não | — |
| VPN que não seja WireGuard | não | app de VPN do usuário |
| Ler a tela de outros apps, teclado (IME) | o Quil não entrega ao app o que está escrito em outros apps. Tocar em outros apps existe (`Quil.touch`, 4.12.0), só com roteiro que o usuário inicia. Teclado (IME) não está implementado | `Quil.touch`, `Quil.overlay`, widget ou atalho |
| Telefonar/enviar SMS sozinho, ler SMS/chamadas | não implementado por privacidade | abrir discador/SMS preenchido |
| Capturar ou gravar a tela sem o consentimento do Android | não | `Quil.screen.record` (pergunta a cada vez); `Quil.screen.capture` (só o próprio app) |
| Emulação de cartão NFC (HCE), cartões bancários | não implementado | só etiquetas NDEF |
| Bluetooth como periférico (servidor GATT) | não implementado | o aparelho como central |
| OCR em outros idiomas sem arquivo treinado | só português e inglês incluídos | `trainedData` (arquivo .traineddata do app) ou `engine: 'termux'` (tesseract no Linux do Quil) |
| Modelos generativos grandes no celular | `Quil.llm` roda GGUF na CPU e, nos 64 bits com Android 9+, na GPU (Vulkan); o limite é a memória (3/4 da RAM em 64 bits, 1 GB em 32 bits) e o desempenho em celular não foi medido | modelos menores/quantizados ou `Quil.ai` com servidor |
| Código agendado rodando continuamente | só execuções curtas (60 s) | `Quil.background.keepAlive(true, {afterClose: true})` (sem garantia do Android) |
| zst, lz4, RAR com senha e criar RAR pelo `Quil.archive` | não. Desde a 4.13.0 ele lê zip, 7z, rar (4 e 5), tar, gz, bz2, xz, cab, lha, iso e cpio, e cria zip, 7z, tar e tar.gz | pacotes no Linux do Quil (`zstd`, `lz4`) |
| DuckDB nativo | não | duckdb-wasm na página |
| `SharedArrayBuffer`, WASM com threads em qualquer aparelho | exige `"threads": true` (4.12.0) e um WebView que aceite isolar a origem: medido no 159 (4 workers em paralelo, 3,2 vezes mais rápido que um por vez) e ausente no 145 | teste `self.crossOriginIsolated`; sem ele, builds sem threads e Web Workers |

## Limites numéricos
| Recurso | Limite |
|---|---|
| Arquivo HTML / pacote | 64 MB / 1 GB |
| Canais abertos | 64 por app |
| `Quil.http.fetch` | resposta 16 MB, corpo ~700 KB, 4 simultâneas |
| `Quil.http.stream` | 256 MB por fluxo, 4 simultâneos |
| Downloads | 16 GB, 4 simultâneos |
| Conexões novas | 60 a cada 10 s |
| `Quil.fs` privado | 16 GB |
| Servidor | corpo 2 MB por padrão (até 16 MB com `maxBody`), 96 conexões, 48 WebSockets, mensagem WS 1 MB |
| Shell isolado | saída 4 MB, 4 processos, comando até 100 mil caracteres, stdin 1 MB, até 10 min (exec; padrão 20 s) |
| Linux na máquina virtual (`Quil.linux`, motor `quil`) | saída 4 MB por fluxo (stdout e stderr; passou disso, `truncated: true`) |
| Linux nativo (o do próprio Quil) | saída 16 MB por fluxo (stdout e stderr), entrada 32 MB, 12 programas e 8 serviços por app, `run` até 6 h (padrão 60 s) |
| Segredos | 500 itens de 64 mil caracteres |
| WASM isolado | módulo 64 MB, resultado 24 MB, até 10 min |
| Modelos ONNX | 512 MB por modelo, 2 por app, entradas 256 MB |
| Script agendado | 128 KB de código, 60 s, 5 endereços de 512 KB |
| Notificações | até 4 atualizações por segundo e 240 por minuto por app (o excesso é juntado; vale a última) |
| Sessão levada a outro aparelho (`Quil.session`) | estado até 2 MB; IndexedDB, permissões e segredos não vão |
| Gravação de tela | até 1 h por gravação |
| Agendamentos | 50 por app, repetição ≥ 15 min |
| IPC | 256 mil caracteres por mensagem |
| Cripto por chamada | 700 KB |

## Comportamentos do Android que você não controla
- Segundo plano pode ser encerrado por memória ou economia de bateria; fechar nos recentes encerra o app.
- Agendamentos só têm horário exato se o usuário ligar "Alarmes e lembretes exatos" para o Quil (medido: 18 ms de atraso em repouso
  profundo); sem isso o Android escolhe o momento. Forçar a parada do Quil apaga os alarmes; eles voltam quando ele é aberto.
- Em repouso profundo a internet só abre por alguns segundos quando o alarme toca: busque pouco e trate a falha.
- Janela flutuante não abre seletores, câmera, diálogos, NFC nem impressão.
- Hardware e sensores variam por aparelho.


<!-- ===== arquivo: quil-app-builder/references/errors.md ===== -->

# Códigos de erro

Toda falha rejeita com `QuilError { code, message, permission? }`. Gerado a partir do código.

| code | significado |
|---|---|
| `accel_error` | A sonda de aceleradores (NNAPI) falhou dentro do próprio processo; a mensagem diz o motivo. O Quil segue normal. |
| `ai_http_error` | A API de IA respondeu com erro. |
| `already` | Não há o que fazer: por exemplo, `Quil.termux.internal.migrate()` num app que já usa o Linux do Quil. |
| `already_exists` | Já existe um item com esse nome (use replace: true quando disponível). |
| `ambiguous` | Mais de um app instalado oferece a linguagem ou o motor pedido: informe `from` com o id do app (a mensagem lista as opções). |
| `android_permission_denied` | Permissão do Android negada (o Quil sugere abrir as Configurações). |
| `android_special_permission_needed` | Falta um acesso especial do Android (o Quil abre a tela dele, no máximo 1 vez por minuto por app; antes de consultas automáticas, confira Quil.access.status()). |
| `android_too_old` | Exige uma versão mais nova do Android. |
| `app_not_found` | O app foi removido enquanto rodava. |
| `ar_install` | O Google Play vai instalar o Google Play Services para RA; volte ao app e tente de novo. `mode: 'sensors'` ou `'3d'` funciona sem ele. |
| `ar_unavailable` | ARCore indisponível, recusado ou incompatível. |
| `artifact_missing` | O arquivo do pacote não está no depósito ou no cache do app e o modo offline não deixa baixar. |
| `audio_busy` | O som está em uso por uma ligação ou outro app: tente de novo depois. |
| `auth_failed` | A autenticação falhou. |
| `auth_required` | A chave exige Quil.auth.confirm recente. |
| `auth_unavailable` | Sem bloqueio de tela configurado. |
| `backpressure` | Fila do WebSocket cheia ou fechado. |
| `bad_alias` | Alias de chave inválido. |
| `bad_archive` | Arquivo compactado inválido ou recusado. |
| `bad_args` | Parâmetros inválidos (a mensagem diz qual). |
| `bad_backup` | Backup inválido ou cortado. |
| `bad_code` | O código para continuar em outro aparelho foi digitado errado (32 letras e números). |
| `bad_data` | Dados, iv ou aad não conferem. |
| `bad_document` | O documento está danificado, incompleto ou não é do formato que a extensão diz. |
| `bad_engine` | O módulo do motor não exporta `create(host)`. |
| `bad_handle` | Canal, arquivo ou conexão já fechado. |
| `bad_image` | (4.12.0) O arquivo não é uma imagem que o Android consiga ler (PNG, JPEG, WebP, GIF, BMP, HEIF). |
| `bad_input` | Nexus: a entrada não confere com o inputSchema da ferramenta (a mensagem lista os campos). |
| `bad_key_type` | A chave não faz esta operação. |
| `bad_media` | Mídia não reconhecida. |
| `bad_method` | Método HTTP não aceito. |
| `bad_mode` | Modo inválido. |
| `bad_name` | Nome inválido (banco de dados ou coleção). |
| `bad_output` | Nexus: a saída do provedor não confere com o outputSchema, veio vazia ou passou do limite; o resultado é descartado. |
| `bad_package` | Nome de pacote recusado. |
| `bad_param` | Parâmetro SQL inválido. |
| `bad_password` | Senha errada ou arquivo alterado. |
| `bad_path` | Caminho inválido ou fora da área permitida. |
| `bad_peer` | Quem respondeu na rede não é o Quil do outro aparelho; gere outro código. |
| `bad_port` | Porta inválida. |
| `bad_provider` | Provedor OAuth inválido: client_id, endpoints https ou hosts de API faltando. |
| `bad_redirect` | Redirecionamento inválido. |
| `bad_request` | Pedido HTTP inválido. |
| `bad_scope` | scope deve ser private ou all. |
| `bad_shader` | O shader do papel de parede animado não compila neste aparelho (a mensagem traz o erro do compilador GLSL). |
| `bad_token` | Token do servidor fora das regras. |
| `bad_type` | Tipo de sensor desconhecido. |
| `bad_url` | URL inválida ou esquema não aceito. |
| `blocked` | Ação bloqueada por segurança. |
| `bluetooth_error` | Falha Bluetooth. |
| `bluetooth_off` | Bluetooth desligado. |
| `body_too_large` | Corpo do pedido grande demais. |
| `bridge_unavailable` | A ponte do Quil não existe nesta página. |
| `busy` | Já há uma operação igual em andamento, ou muitas ao mesmo tempo. |
| `camera_error` | A câmera falhou ao fotografar ou gravar. |
| `camera_unavailable` | Nenhum app de câmera. |
| `cancelled` | Cancelado pelo usuário, por stream.close ou por revogação. |
| `changed` | Outra pessoa entrou no app enquanto a sessão era guardada: nada foi gravado por cima. Guarde de novo. |
| `channel_muted` | (4.12.0) O usuário silenciou, nas configurações do Android, esta categoria de notificação do app (ou o app inteiro). Não insista: `Quil.notifications.channels()` mostra o que está silenciado. |
| `checksum_mismatch` | A imagem da distribuição baixada não confere com o SHA-256 publicado e foi apagada. Tente de novo; se repetir, a rede está alterando o arquivo. |
| `chunk_too_large` | Pedaço de arquivo grande demais. |
| `cleartext_blocked` | http/ws só na rede local ou no próprio aparelho. |
| `close_databases_first` | Feche os bancos antes. |
| `closed` | Conexão encerrada. |
| `compiler_error` | O compilador da linguagem falhou ou não devolveu `{js, diagnostics}`: é defeito do compilador, não do programa (erros do programa vêm em `diagnostics`). |
| `contract_changed` | Nexus: durante a chamada, o provedor foi atualizado com um contrato diferente; chame de novo e confirme a escolha. |
| `crc_error` | CRC inválido. |
| `crypto_error` | Erro do Keystore/criptografia. |
| `cycle` | Nexus: A chama B que chama A (ou o mesmo app duas vezes na corrente de chamadas); a mensagem mostra o caminho. |
| `denied` | O usuário não autorizou o vínculo na página do serviço. Siga sem ele e só peça de novo se o usuário tocar. |
| `deps_failed` | A saída de uma ferramenta de dependências veio em formato inesperado. |
| `depth_exceeded` | Nexus: mais de 3 apps na corrente de chamadas. |
| `disconnected` | A conta foi desconectada (ou os tokens não vieram no backup): conecte de novo. |
| `empty` | O documento não tem texto (por exemplo, um PDF só de imagens): ofereça OCR com `Quil.ocr`. |
| `exists` | Já existe (use overwrite quando disponível). |
| `exit_nonzero` | O programa terminou com erro (e.result tem a saída). |
| `gpu_error` | O shader não compilou ou a GPU falhou ao executar (a mensagem traz o registro do driver). |
| `grant_invalid` | Nexus: o arquivo emprestado não existe, não é de texto no inputSchema, ou deixou de estar aberto no app que chamou. |
| `health_error` | O Conexão Saúde recusou a operação. |
| `host_key_changed` | A chave do servidor SSH não é a guardada (ou a fixada em hostKey): possível ataque ou servidor reinstalado. Confirme com o usuário antes de Quil.ssh.forgetHost. |
| `host_key_unknown` | Servidor SSH desconhecido e strict: true. |
| `http_error` | O servidor respondeu com erro (downloads). |
| `install_failed` | A instalação da linguagem falhou ou o programa não executa depois de instalado (a mensagem traz o motivo dado pelo gerenciador de pacotes). Se o repositório estava sendo publicado naquele minuto, o Quil já esperou e tentou de novo até três vezes. Se o erro for "CANNOT LINK EXECUTABLE", o Quil já tentou atualizar os pacotes uma vez; tente de novo ou Quil.termux.internal.reset(). |
| `integrity` | SHA-256 diferente do esperado. |
| `internal` | Erro inesperado no Quil (registrado em Atividade). |
| `io_error` | Erro de leitura ou gravação. |
| `is_directory` | O caminho é uma pasta. |
| `json_incomplete` | O modelo parou antes de fechar o JSON pedido em `json`: aumente `maxTokens` ou simplifique o esquema. |
| `key_invalidated` | A chave foi invalidada pelo Android. |
| `language_missing` | A linguagem pedida não está instalada neste Linux e a chamada proibiu instalar (install:false), ou ela não existe no repositório deste Linux. Quil.languages.ensure(id) instala; Quil.languages.list() diz o que existe. |
| `limit_reached` | Limite de canais ou itens atingido. |
| `linux_error` | O Linux interno não ligou ou parou (a mensagem diz o motivo). |
| `linux_install_failed` | O Linux que vem no Quil não ficou pronto (a mensagem traz o fim da saída). Quase sempre é falta de espaço: libere e tente de novo. |
| `linux_stopped` | O Linux interno está desligado. |
| `location_disabled` | Localização desligada no aparelho. |
| `lock_invalid` | O lock de dependências não tem o formato quil-lock/2 ou está incompleto (a mensagem diz o que falta). |
| `manager_missing` | Python, Node ou o gerenciador pedido não está instalado neste app (instale com Quil.packages.install). |
| `memory_limit` | O programa isolado passou do limite de memória. |
| `midi_error` | Falha MIDI. |
| `migrate_failed` | A passagem do ambiente antigo para o Linux do Quil falhou e nada mudou: o antigo continua valendo. |
| `missing_actions` | `Quil.interface.ready()` não trouxe todas as ações essenciais (`status().essential`); a tela original do Quil volta se elas não vierem. |
| `missing_volume` | Falta uma parte do arquivo dividido (a mensagem diz qual): todas precisam estar na mesma pasta. |
| `modbus_exception` | Exceção Modbus. |
| `model_error` | O modelo ONNX não carregou ou não executou (formato, formas ou tipos). |
| `mqtt_refused` | O broker recusou. |
| `network_blocked` | Destino bloqueado pela política de rede (permissão do destino). |
| `network_error` | Falha de rede. |
| `nfc_error` | Falha na etiqueta. |
| `nfc_off` | NFC desligado. |
| `no_calendar` | Nenhum calendário gravável. |
| `no_lock` | O perfil do usuário não tem PIN nem digital; ele pode pôr um em Ajustes → Perfis do Quil. Siga sem a confirmação ou explique por que precisa. |
| `no_provider` | Nexus: nenhum app instalado oferece a ferramenta pedida. |
| `no_public_key` | Chave simétrica não tem parte pública. |
| `no_space` | Pouco espaço no aparelho. |
| `not_allowed` | O Android não permite isto agora (ex.: app fora da tela). |
| `not_chosen` | Nexus: o usuário não escolheu um provedor (cancelou o diálogo) ou não há tela para perguntar (janela flutuante, app fechado). |
| `not_empty` | A pasta escolhida pelo usuário não está vazia: use `removeEntry(nome, { recursive: true })` só depois de confirmar com ele. |
| `not_found` | Arquivo, item ou aparelho não encontrado. |
| `not_owner` | A porta não é de um servidor deste app (Quil.tunnel só publica portas do próprio app). |
| `not_signed_in` | Ninguém entrou neste app: chame `Quil.login()` a partir de um toque. |
| `notifications_disabled` | Notificações desligadas no Android. |
| `ocr_language` | Idioma de OCR indisponível (incluídos: por, eng; outros com trainedData). |
| `other_app` | Backup de outro app (allowOtherApp). |
| `out_of_memory` | Memória insuficiente. |
| `password` | O arquivo tem senha, ou a senha passada em `password` está errada. Peça a senha ao usuário; não a guarde. |
| `password_required` | Backup cifrado: informe a senha. |
| `path_blocked` | Caminho protegido. |
| `permission_denied` | O usuário negou (ou revogou) a permissão em e.permission. |
| `permission_not_permanent` | Agendamentos exigem "Permitir sempre" (e.permission) — peça para ajustar em Detalhes do app. |
| `permission_revoked` | O usuário retirou a permissão no meio da operação, que foi encerrada. |
| `port_in_use` | Porta ocupada. |
| `provider_gone` | Nexus: durante a chamada, o app provedor foi removido ou deixou de oferecer a ferramenta. |
| `provider_not_found` | Nexus: o app indicado em provider não oferece a ferramenta (ou a escolha do usuário já não existe). |
| `provider_unavailable` | Nexus: a ferramenta existe, mas não pode rodar agora (desligada, sem permissão do provedor, pacote inválido ou runtime ausente); a mensagem diz o motivo. |
| `quota` | O navegador do aparelho não aceitou o tamanho dos dados do app que vieram na cópia ou do outro aparelho. |
| `quota_exceeded` | Cota de armazenamento do app atingida. |
| `rate_limited` | Nexus: mais de 40 chamadas por minuto deste app. |
| `rate_not_allowed` | Taxa de sensor recusada. |
| `read_only` | Etiqueta protegida. |
| `record_error` | A gravação de tela não iniciou ou falhou. |
| `redirect_blocked` | Redirecionamento recusado (redirect: 'error'). |
| `refused` | O outro lado recusou: código de continuidade já usado ou vencido, ou o Android não abriu a janela compacta (o app precisa estar à vista e o recurso ligado). |
| `request_expired` | Pedido já respondido ou expirado (30 s). |
| `response_too_large` | Resposta maior que o limite (use stream ou download). |
| `result_too_large` | Resultado da consulta grande demais: pagine com LIMIT. |
| `revoked` | Nexus: durante a chamada, o usuário revogou a permissão, desligou a ferramenta ou desfez a escolha; o resultado tardio foi descartado. |
| `runtime_error` | O runtime embutido não carregou. |
| `runtime_not_declared` | Declare o runtime em "runtimes" no manifesto. |
| `sandbox_error` | O processo isolado falhou. |
| `script_error` | O código (isolado ou Python) terminou com exceção; a mensagem traz o rastro. |
| `secret_expired` | O segredo passou da validade (expiresAt). |
| `secret_host_denied` | O segredo não pode ir para este destino (regra hosts). |
| `secret_not_exportable` | Segredo preso a destinos ou não exportável: use Quil.secrets.placeholder no cabeçalho. |
| `sensor_unavailable` | O aparelho não tem o sensor. |
| `sftp_error` | O servidor recusou a operação de SFTP. |
| `spawn_failed` | O Android não deixou iniciar o programa (o número do erro vem na mensagem). |
| `speech_error` | Reconhecimento de fala falhou (speech_<motivo>). |
| `sql_blocked` | Comando SQL proibido. |
| `sql_error` | Erro do SQLite (a mensagem diz qual). |
| `ssh_error` | Falha da conexão ou do canal SSH (a mensagem diz qual; ex.: servidor sem SFTP). |
| `tampered` | O que chegou do outro aparelho veio incompleto ou alterado e foi descartado; nada mudou aqui. Envie de novo. |
| `termux_internal_needs_allow` | O Linux nativo exige a permissão termux em Permitir (não "só desta vez"): peça para ajustar em Detalhes do app. |
| `timeout` | Tempo esgotado. |
| `tls_error` | Certificado recusado ou TLS falhou. |
| `too_large` | Dados maiores que o limite. |
| `too_long` | Duração acima do limite. |
| `too_many_attempts` | Muitas tentativas seguidas com código ou PIN errado: espere o tempo que a mensagem diz. |
| `too_many_entries` | Entradas demais no arquivo. |
| `too_many_redirects` | Redirecionamentos demais. |
| `too_many_requests` | Requisições simultâneas demais. |
| `tool_failed` | Nexus: a ferramenta lançou um erro ou terminou sem resultado (a mensagem traz o que ela disse). |
| `trusted_mode_off` | O Linux nativo (proot) só roda com o Modo de código confiável, que só o usuário liga em Ajustes; sem ele use a máquina virtual (backend 'linux') ou Python/Node isolados. Não peça ao usuário para ligar sem explicar o risco. |
| `tts_error` | Falha ao falar. |
| `tts_language` | Idioma de voz indisponível. |
| `tts_unavailable` | Sem mecanismo de voz. |
| `tts_voice` | A voz pedida não existe neste aparelho (veja Quil.tts.voices()). |
| `tunnel_failed` | O serviço do link público não devolveu um endereço (a mensagem traz o texto dele). |
| `type_mismatch` | Foi pedido um arquivo onde há uma pasta, ou o contrário (em `showDirectoryPicker`, vira `TypeMismatchError`). |
| `unavailable` | Indisponível nesta situação (ex.: janela flutuante). |
| `unavailable_background` | O app está rodando fechado (sem tela): reabra para fazer isto. |
| `unavailable_floating` | Não funciona na janela flutuante: abra o app inteiro. |
| `unknown_method` | Método nativo inexistente (nome errado em Quil.call). |
| `unknown_permission` | Id de permissão inexistente. |
| `unreachable` | O outro aparelho não respondeu: os dois precisam estar na mesma rede, com o código ainda aberto na tela. Sem rede comum, envie por arquivo. |
| `unsupported` | O aparelho ou o Android não oferece isto. |
| `unsupported_encryption` | Tipo de cifra que o Quil não abre: RAR com senha e misturas raras de zip. Descompacte em outro programa ou use zip AES ou 7z. |
| `unsupported_format` | Formato de compactação não suportado. |
| `unsupported_runtime` | Nexus: o runtime da ferramenta não tem execução neste aparelho ou nesta versão (wasm e shell; Node e Python só em 64 bits). |
| `usb_error` | Falha USB. |
| `vault_corrupted` | O cofre não pôde ser lido. |
| `vpn_error` | A VPN não ligou (configuração, servidor ou Android). |
| `wrong_key` | Senha ou chave errada, ou o banco não está no modo (cifrado/comum) pedido. |
| `ws_failed` | WebSocket não conectou. |
| `zip_bomb` | Compressão suspeita. |


<!-- ===== arquivo: quil-app-builder/references/api/quil.d.ts ===== -->

```ts
// Quil SDK — referência completa de window.Quil (a versão desta edição está em scripts/edition.json e em Quil.version).
// Este arquivo é a FONTE DE VERDADE dos nomes: se não está aqui, não existe. Confira com scripts/validate.mjs.
//
// Convenções
// - Tudo devolve Promise (salvo funções puras marcadas "síncrona"). Falhas rejeitam com QuilError {code, message, permission?}.
// - "Permissão: x" = o Quil confere a cada chamada; se ainda não houver decisão, pergunta ao usuário na hora.
// - Canais (ws, tcp, udp, servidor, sensores, downloads, shell, Bluetooth...) têm `stop()`/`close()`; todos são
//   fechados quando o app fecha, a página recarrega ou a permissão que os autorizou é revogada.
// - Android mínimo: 8 (API 26). Diferenças no Android 8 e 9 e em 32 bits: references/compatibility.md.
// - Status: [testado] exercitado no emulador desta versão · [parcial] · [não validado] implementado, sem hardware real
//   (não há aparelho físico para testar). O app Termux nunca é usado: o Linux nativo (permissão termux) é do próprio Quil
//   e só existe com o Modo de código confiável ligado pelo usuário em Ajustes.
// - Marcados com (3.5.0) exigem "minQuil": "3.5.0".

type Bytes = string | ArrayBuffer | ArrayBufferView | Blob;
type Json = any;

interface QuilError extends Error {
  name: 'QuilError';
  /** Código estável (veja references/errors.md). */
  code: string;
  /** Permissão envolvida, quando code = 'permission_denied'. */
  permission?: string;
}

interface Emitter {
  on(event: string, fn: (...args: any[]) => void): this;
  off(event: string, fn: (...args: any[]) => void): this;
  once(event: string, fn: (...args: any[]) => void): this;
}

interface Stoppable { sid: string; stop(): Promise<any>; }

declare const Quil: QuilApi;

interface QuilApi {
  /** Versão do SDK injetado, ex.: "3.5.0". */
  version: string;
  /** Chama um método nativo pelo nome (lista em references/api/methods.md). Use as funções abaixo sempre que possível. */
  call(method: string, params?: object): Promise<any>;
  /**
   * O que este aparelho e este Quil oferecem. [testado]
   * @example const c = await Quil.capabilities(); c.modules.find(m => m.namespace === 'nfc').status
   */
  capabilities(): Promise<{
    sdk: string; androidSdk: number; abis: string[]; methods: string[];
    /** (4.3.0) Arquitetura das bibliotecas nativas em uso (arm64, arm, x86_64, x86) e se rodam por um tradutor. */
    libraryAbi: string; translated: boolean;
    modules: { namespace: string; status: 'tested' | 'partially_tested' | 'implemented_unverified' | 'requires_termux'; permissions: string[]; note: string }[];
    permissions: { id: string; title: string; risk: string; state: 'allow' | 'ask' | 'deny'; declared: boolean }[];
    unsupported: { feature: string; alternative: string }[];
    limits: Record<string, number>;
  }>;

  app: QuilAppInfo;
  permissions: QuilPermissions;
  logs: QuilLogs;
  feedback: QuilFeedback;
  errors: QuilErrors;
  diagnostics: QuilDiagnostics;
  crashes: QuilCrashes;
  developerNotes: QuilDeveloperNotes;
  launcher: QuilLauncher;
  access: QuilAccess;
  controlCenter: QuilControlCenter;
  notificationListener: QuilNotificationListener;
  appWidgets: QuilAppWidgets;
  /** (4.12.0) Elementos sobre outros apps: ilha, bolha, alça, filtro, informações e páginas. */
  overlay: QuilOverlay;
  /** (4.12.0) Roteiros de toques em outros apps, sempre iniciados pelo usuário. */
  touch: QuilTouch;
  display: QuilDisplay;
  customization: QuilCustomization;
  wallpaper: QuilWallpaper;
  lockscreen: QuilLockscreen;
  tiles: QuilTiles;
  files: QuilFiles;
  fs: QuilFs;
  sql: QuilSql;
  http: QuilHttp;
  download: QuilDownload;
  ws: QuilWs;
  tcp: QuilTcp;
  udp: QuilUdp;
  net: QuilNet;
  discovery: QuilDiscovery;
  mqtt: QuilMqtt;
  server: QuilServer;
  tunnel: QuilTunnel;
  ssh: QuilSsh;
  shell: QuilShell;
  termux: QuilTermux;
  linux: QuilLinux;
  hardware: QuilHardware;
  compute: QuilCompute;
  llm: QuilLlm;
  accounts: QuilAccounts;
  google: QuilGoogle;
  packages: QuilPackages;
  languages: QuilLanguages;
  zoom: QuilZoom;
  python: QuilPython;
  node: QuilNode;
  compiler: QuilCompiler;
  git: QuilGit;
  ffmpeg: QuilFfmpeg;
  terminal: QuilTerminal;
  ocr: QuilOcr;
  crypto: QuilCrypto;
  auth: QuilAuth;
  secrets: QuilSecrets;
  archive: QuilArchive;
  backup: QuilBackup;
  vector: QuilVector;
  ai: QuilAi;
  location: QuilLocation;
  /** (V5) Receptor GNSS: satélites, NMEA, medições brutas. Permissão location. */
  gnss: QuilGnss;
  contacts: QuilContacts;
  calendar: QuilCalendar;
  sensors: QuilSensors;
  device: QuilDevice;
  screen: QuilScreen;
  events: QuilEvents;
  system: QuilSystem;
  share: QuilShare;
  print: QuilPrint;
  media: QuilMedia;
  speech: QuilSpeech;
  tts: QuilTts;
  camera: QuilCamera;
  clipboard: QuilClipboard;
  notifications: QuilNotifications;
  scheduler: QuilScheduler;
  background: QuilBackground;
  ipc: QuilIpc;
  nexus: QuilNexus;
  bluetooth: QuilBluetooth;
  usb: QuilUsb;
  serial: QuilSerial;
  nfc: QuilNfc;
  midi: QuilMidi;
  escpos: QuilEscpos;
  stream: QuilStream;
  wasm: QuilWasm;
  models: QuilModels;
  runtimes: QuilRuntimes;
  pyodide: QuilPyodide;
  ts: QuilTs;
  widgets: QuilWidgets;
  health: QuilHealth;
  vpn: QuilVpn;
  ar: QuilAr;
  /** (4.12.0) Entrar com um perfil do Quil, sem servidor. */
  login: QuilLogin;
  /** (4.12.0) O app como tela do Quil. Permissão interface. */
  interface: QuilInterface;
  /** (4.12.0) Linguagens e motores feitos por apps. */
  forge: QuilForge;
  /** (4.12.0) Continuar em outro aparelho. */
  session: QuilSession;
  /** (4.13.0) O perfil de desempenho que a pessoa escolheu para este app, e a medição. */
  performance: QuilPerformance;
  /** (4.13.0) Provas de que um programa rodou neste aparelho. */
  compat: QuilCompat;
}

// ====================================================================== app, permissões, registro

interface QuilAppInfo {
  /** Identidade deste app. [testado] */
  info(): Promise<{ id: string; manifestId: string; name: string; version: string; origin: string; kind: 'single' | 'bundle'; sdk: string; methods: string[];
    /**
     * (4.8.0) Datas em UTC (ISO-8601). createdDeclared: o que o AUTOR declarou em `created` no manifesto (null se não declarou: nunca é inventada,
     * nem pela data dos arquivos); installedAt: primeira instalação neste Quil; lastUpdateAt: última atualização ou volta a uma versão guardada
     * aplicada (null se nunca atualizou). Uma atualização que falha não muda nenhuma. Formate no fuso do aparelho (`new Date(iso)`). [testado no emulador]
     */
    dates: { createdDeclared: string | null; installedAt: string; lastUpdateAt: string | null };
    /**
     * (V5) Garantia de rede real. strictOffline: o usuário (ou a importação de um app sem permissões de rede) ligou o modo
     * offline estrito; sealedProcess: a página roda no processo que o kernel isola da rede; networkGuarantee 'kernel' =
     * nada sai (nem WebRTC, WebSocket ou DNS; medido); 'best_effort_webrtc_possible' = sem permissão de rede o Quil bloqueia
     * o que passa por ele, mas o WebRTC da página ainda consegue sair. [testado no emulador]
     */
    isolation: { strictOffline: boolean; sealedProcess: boolean; networkGuarantee: 'kernel' | 'best_effort_webrtc_possible' } }>;
  /** (3.5.0) Ação de um toque em widget ('widget' ou o texto do botão), entregue uma vez; null se abriu normalmente. [testado] */
  launchAction(): Promise<string | null>;
  /** (3.5.0) fn(ação) a cada toque em widget, inclusive a pendente na abertura. [testado] */
  onLaunch(fn: (action: string) => void): Promise<Stoppable>;
  /**
   * (4.12.0) O que o usuário mandou pelo menu Compartilhar do Android; o manifesto declara `share`. Cada item sai uma vez. Com fn, vale também
   * para o que chegar com o app aberto. [testado no emulador]
   */
  shared(): Promise<SharedItem[]>;
  shared(fn: (item: SharedItem) => void): Promise<Stoppable>;
  /** (4.12.0) Atalho deste app (ou, com o id, de um item de `shortcuts` do manifesto) na tela inicial, que pergunta à pessoa. false = ela não aceita atalhos. */
  pinShortcut(id?: string): Promise<boolean>;
}
interface SharedItem { title?: string; text?: string; at: number; files: File[] }

interface QuilPermissions {
  /** Declaradas, concedidas, negadas e estado de cada permissão. [testado] */
  list(): Promise<{ declared: string[]; granted: string[]; denied: string[]; states: Record<string, 'allow' | 'ask' | 'deny'> }>;
  /** true só se PERMITIDA agora; nunca pergunta. [testado] */
  has(name: string): Promise<boolean>;
  /** Pergunta agora (se ainda não houver decisão). Resolve true/false; não rejeita quando negado. [testado] */
  request(name: string): Promise<boolean>;
}

interface QuilLogs {
  /** Registro de atividade deste app (mais recente primeiro): decisões, comandos, negações, erros. [testado] */
  read(limit?: number): Promise<{ t: number; type: string; detail: string }[]>;
  /** Anota uma linha do app (aparece em Detalhes > Atividade). Não coloque dados sensíveis. [testado] */
  add(message: string): Promise<any>;
  /** (4.4.0) Log persistente na central Feedback e Erros (local; segredos mascarados; 120 por minuto). [testado] */
  write(level: 'trace' | 'debug' | 'info' | 'warn' | 'error' | 'critical', message: string, data?: any, o?: { code?: string; operationId?: string }): Promise<any>;
  info(message: string, data?: any): Promise<any>;
  warn(message: string, data?: any): Promise<any>;
  error(message: string, data?: any): Promise<any>;
}

// ====================================================================== (4.4.0) Feedback e Erros

/**
 * Central Feedback e Erros do Quil: tudo fica no aparelho (nada vai para a internet). Erros não tratados da página
 * (window error e unhandledrejection) entram sozinhos, com o rastro; falhas de chamadas do SDK, do motor Python/Node e
 * quedas da página também. O usuário vê tudo em Feedback e Erros e pode gerar um pacote .quilrepair para outra IA.
 */
type FeedbackType = 'bug' | 'suggestion' | 'complaint' | 'improvement' | 'feature' | 'rating' | 'other';
interface FeedbackData {
  type?: FeedbackType; title?: string; description?: string; priority?: 'low' | 'normal' | 'high' | 'critical';
  rating?: 1 | 2 | 3 | 4 | 5; screen?: string; steps?: string; expected?: string; observed?: string;
  /** true (padrão): liga os erros recentes do app ao feedback */
  includeLogs?: boolean; context?: Record<string, any>;
}
interface QuilFeedback {
  /** Formulário NATIVO do Quil (o usuário escreve). prefill só sugere o texto. -> {sent, id?}. Não funciona na janela flutuante. */
  open(prefill?: FeedbackData): Promise<{ sent: boolean; id?: number }>;
  /** Sem formulário (a tela é do app). 30 por hora. [testado] */
  send(f: FeedbackData): Promise<{ sent: true; id: number }>;
  /** Botão flutuante "Feedback" que abre o formulário. */
  button(o?: { label?: string; position?: 'bottom-right' | 'bottom-left' | 'top-right' | 'top-left'; prefill?: FeedbackData }): { element: HTMLElement; remove(): void };
}
interface QuilErrors {
  /** Registra um erro tratado. [testado] */
  report(error: any, o?: { severity?: 'WARNING' | 'ERROR' | 'CRITICAL'; code?: string; title?: string; operationId?: string; context?: Record<string, any> }): Promise<any>;
  /** Roda fn; se lançar ou a promessa falhar, registra e repassa o erro. */
  capture<T>(fn: () => T | Promise<T>, o?: { code?: string; operationId?: string }): Promise<T>;
}
interface DiagRecord {
  id: number; appVersion: string; quilVersion: string; created: number; lastSeen: number; severity: string;
  category: 'error' | 'crash' | 'runtime' | 'webview' | 'sdk' | 'log' | 'feedback'; source: string; code: string | null;
  title: string | null; message: string; stack: string | null; file: string | null; line: number | null; count: number;
  state: 'new' | 'analyzing' | 'confirmed' | 'planned' | 'fix_proposed' | 'fixed_by_developer' | 'awaiting_validation' | 'validated' | 'reopened' | 'archived';
}
interface QuilDiagnostics {
  /** Só os registros DESTE app. [testado] */
  list(o?: { categories?: string[]; minSeverity?: string; states?: string[]; text?: string; limit?: number }): Promise<DiagRecord[]>;
  summary(): Promise<{ critical: number; openErrors: number; pendingFeedback: number; total: number; recurrent: number; pendingSuggestions: number; fixed: number }>;
  /** Notas de desenvolvimento importadas (quil.development.json), por versão. */
  notes(): Promise<{ appVersion: string; imported: number; notes: any }[]>;
}
interface QuilCrashes {
  /** (4.4.0) Quedas da página e falhas de processo deste app (= diagnostics.list com categories crash/webview). */
  list(o?: { minSeverity?: string; states?: string[]; text?: string; limit?: number }): Promise<DiagRecord[]>;
}
interface QuilDeveloperNotes {
  /** (4.4.0) = Quil.diagnostics.notes(). */
  list(): Promise<{ appVersion: string; imported: number; notes: any }[]>;
}

// ====================================================================== (4.4.0) tela inicial, papel de parede, bloqueio, blocos

/**
 * O Android NÃO deixa um app comum substituir a central de controle (cortina) nem a tela de bloqueio segura. O que há:
 * ser a tela inicial (o usuário escolhe), blocos nas configurações rápidas, aparecer sobre a tela de bloqueio sem
 * desbloquear e trocar os papéis de parede.
 */
/** tv (4.5.1): entrada da TV (LEANBACK_LAUNCHER). Na Android TV quase todos os apps só têm essa; a lista traz as duas. */
interface InstalledApp { package: string; activity: string; label: string; system: boolean; tv: boolean; icon?: string }
interface QuilLauncher {
  /** Sem permissão. isHome: este app é a tela inicial e o Quil é o launcher padrão. */
  status(): Promise<{ chosen: boolean; quilIsDefault: boolean; isHome: boolean; runningAsHome: boolean }>;
  /** Apps da gaveta (permissão launcher). icons: data: URL PNG. [testado] */
  apps(o?: { icons?: boolean; size?: number; includeQuil?: boolean }): Promise<InstalledApp[]>;
  /** Abre um app da gaveta (telas internas de outros apps não). [testado] */
  launch(pkg: string, activity?: string): Promise<any>;
  details(pkg: string): Promise<any>;
  /** Confirmação no Quil + escolha do launcher no Android. Deixe sempre um botão Quil.launcher.openQuil(). [testado sem a escolha do Android] */
  setAsHome(): Promise<{ chosen: boolean; isHome: boolean }>;
  clearHome(): Promise<boolean>;
  openQuil(): Promise<any>;
  /** (4.5.0) Apps mais usados nos últimos `days` (1–60). Permissão apps.usage + acesso especial "Acesso ao uso" (usageStats). [implementado] */
  usage(o?: { days?: number; limit?: number }): Promise<{ package: string; label: string; totalMs: number; lastUsed: number }[]>;
}
/** (4.5.0) Acessos especiais do Android dados ao Quil (camada Android -> Quil da Central de permissões). Sem permissão. */
interface QuilAccess {
  status(): Promise<{ id: 'allFiles' | 'overlay' | 'notificationListener' | 'usageStats' | 'writeSettings' | 'dnd' | 'battery' | 'exactAlarm'; title: string; purpose: string; supported: boolean; granted: boolean }[]>;
  /** Abre a tela do Android onde o usuário liga o acesso (no máximo uma a cada 5 s). Erros: unsupported, rate_limited. */
  open(id: string): Promise<boolean>;
}
interface MediaSessionInfo { package: string; app: string; title: string | null; artist: string | null; album: string | null; durationMs: number;
  state: 'playing' | 'paused' | 'stopped' | 'buffering' | 'none' | 'other'; positionMs: number; canPause: boolean; canSkip: boolean; canSeek: boolean; }
/**
 * (4.5.0) Central de controle DENTRO do app (o Android não deixa substituir a do sistema). Permissão controlcenter.
 * Brilho do sistema: acesso "Alterar configurações do sistema"; Não Perturbe: acesso "Não perturbe"; mídia: acesso a
 * notificações — sem o acesso: android_special_permission_needed (e.permission = id do acesso) e a tela do Android abre
 (no máximo 1 vez por minuto por app e acesso; confira Quil.access.status() antes de consultas automáticas).
 [testado no emulador: volume, brilho, Não Perturbe, mídia de outro app; lanterna sem hardware]
 */
interface QuilControlCenter {
  status(): Promise<{ volume: Record<'music' | 'ring' | 'alarm' | 'notification' | 'call' | 'system', { value: number; max: number; min: number }>;
    ringerMode: 'normal' | 'vibrate' | 'silent'; brightness: { value: number | null; auto: boolean; canChange: boolean };
    torch: { available: boolean; on: boolean | null }; dnd: { mode: string; canChange: boolean }; media: { canControl: boolean } }>;
  volume(o: { stream?: 'music' | 'ring' | 'alarm' | 'notification' | 'call' | 'system'; value?: number; delta?: number; show?: boolean }): Promise<{ value: number; max: number }>;
  torch(on?: boolean): Promise<boolean>;
  brightness(o: number | { value?: number; auto?: boolean }): Promise<{ value: number | null; auto: boolean; canChange: boolean }>;
  dnd(mode: 'all' | 'priority' | 'alarms' | 'none'): Promise<{ mode: string }>;
  media: {
    list(): Promise<MediaSessionInfo[]>;
    command(action: 'play' | 'pause' | 'toggle' | 'next' | 'previous' | 'stop' | 'seek', o?: { package?: string; positionMs?: number }): Promise<{ package: string }>;
    /** (4.12.0) fn(sessões) a cada mudança: música, pausa, app que abriu ou fechou. Prefira a isto a perguntar de tempos em tempos. */
    watch(fn: (sessions: MediaSessionInfo[]) => void): Promise<Stoppable>;
    /** (4.12.0) Capa do que está tocando como data URL (ou null). */
    art(o?: string | { package?: string }): Promise<string | null>;
  };
  /** Painel do próprio Android (os interruptores de Wi-Fi etc. ficam nele: o Android 10+ não deixa apps ligarem o Wi-Fi). */
  panel(name: 'internet' | 'wifi' | 'volume' | 'nfc' | 'bluetooth' | 'display' | 'sound' | 'battery' | 'location' | 'settings'): Promise<boolean>;
}
interface DisplayInfo { width: number; height: number; density: number; dpi: number; rotation: 0 | 90 | 180 | 270; orientation: 'portrait' | 'landscape';
  refreshRate: number; refreshRates: number[]; systemBars: { top: number; left: number; bottom: number; right: number } | null;
  keyboard: { visible: boolean; height: number }; cutout: { top: number; left: number; bottom: number; right: number; rects: { x: number; y: number; width: number; height: number }[] } | null;
  cutoutMode: 'default' | 'shortEdges' | 'never' | 'always'; brightness: number | null; tv: boolean; hdr: boolean; wideColor: boolean;
  input: { keyboard: boolean; mouse: boolean; touch: boolean; gamepads: { id: number; name: string }[] };
  /** (4.8.0) Política de janela em vigor: tela cheia e zoom, de onde vem cada um, e se está em janela dividida ou em PiP. */
  window: WindowInfo & { multiWindow: boolean; pip: boolean }; }
/** (4.8.0) Tela cheia e zoom da janela: o que VALE (o usuário vence o app) e de onde vem (`user` | `app` | `manifest` | `default`). */
interface WindowInfo { immersive: boolean; source: 'user' | 'app' | 'manifest' | 'default'; declared: 'standard' | 'immersive' | null; user: 'follow' | 'always' | 'never';
  zoom: { page: boolean; source: 'user' | 'manifest' | 'default'; declared: 'fixed' | 'page'; user: 'follow' | 'page' | 'fixed' }; }
type OverlayGravity = 'top' | 'bottom' | 'left' | 'right' | 'center' | 'top-left' | 'top-right' | 'bottom-left' | 'bottom-right';
interface OverlayOptions {
  /** Mesmo id = atualiza o que já está na tela. Sem id = o nome do tipo. */ id?: string;
  gravity?: OverlayGravity; x?: number; y?: number;
  /** dp, '80%' ou 'full'. */ width?: number | string; height?: number | string;
  background?: string; color?: string; radius?: number; opacity?: number; draggable?: boolean; closeOnOutside?: boolean;
  /** true: continua na tela depois que o app fecha (a notificação fixa tem Parar). */ persist?: boolean;
  title?: string; text?: string; icon?: string; trailing?: string; badge?: string; progress?: number;
  timer?: { until: number } | { since: number }; buttons?: { id: string; label: string }[]; expanded?: boolean; /** ms; 0 = não recolhe sozinha. */ autoCollapse?: number;
  lines?: string[]; live?: ('clock' | 'battery' | 'temperature' | 'ram' | 'net' | 'hz')[];
  /** Página do próprio app (kind 'web'). */ page?: string; bar?: boolean;
  /** O que o toque abre (ilha, bolha e alça). */ open?: OverlayOptions & { kind: 'web' | 'island' | 'filter' | 'hud' };
  onevent?: (type: 'tap' | 'expand' | 'collapse' | 'action' | 'moved' | 'closed', d: { id: string; button?: string; x?: number; y?: number; reason?: string; expanded?: boolean }) => void;
}
interface OverlayInfo { id: string; kind: string; x: number; y: number; width: number; height: number; opacity: number; expanded: boolean; persist: boolean; touchable: boolean }
interface OverlayHandle { id: string; info: OverlayInfo; update(change: OverlayOptions): Promise<OverlayInfo>; close(): Promise<boolean>; on(fn: OverlayOptions['onevent']): { stop(): void } }
/**
 * (4.12.0) Elementos sobre outros apps. Permissão: overlay.elements + "Exibir sobre outros apps" no Android. Até 6 por app. Guia: modules/outside.md.
 * [testado no emulador] Erros: android_special_permission_needed, limit_reached, not_allowed, bad_args, unsupported (offline estrito).
 */
interface QuilOverlay {
  status(): Promise<{ android: boolean; showing: OverlayInfo[]; kinds: string[]; live: string[]; max: number }>;
  show(o: OverlayOptions & { kind: 'island' | 'bubble' | 'edge' | 'filter' | 'hud' | 'web' }): Promise<OverlayHandle>;
  island(o: OverlayOptions): Promise<OverlayHandle>;
  bubble(o: OverlayOptions): Promise<OverlayHandle>;
  edge(o: OverlayOptions): Promise<OverlayHandle>;
  /** O toque passa para o app de baixo; opacidade máxima 0,8 (acima disso o Android bloqueia o toque). */
  filter(o: OverlayOptions): Promise<OverlayHandle>;
  hud(o: OverlayOptions): Promise<OverlayHandle>;
  web(o: OverlayOptions & { page: string }): Promise<OverlayHandle>;
  /** Sem id: fecha todos deste app. */
  close(id?: string): Promise<any>;
}
/** Texto, {text, exact}, {id} do elemento, ou posição de 0 a 1. */
type TouchTarget = string | { text: string; exact?: boolean } | { id: string } | { x: number; y: number } | [number, number];
type TouchStep = { tap: TouchTarget; times?: number; every?: number; timeout?: number } | { hold: TouchTarget; ms?: number } | { swipe: [number, number][]; ms?: number }
  | { pinch: { x?: number; y?: number; from: number; to: number }; ms?: number } | { type: string; into?: TouchTarget } | { key: 'back' | 'home' | 'recents' | 'notifications' | 'quicksettings' }
  | { wait: number } | { waitFor: TouchTarget; timeout?: number } | { waitGone: TouchTarget; timeout?: number } | { if: TouchTarget; then: TouchStep[]; else?: TouchStep[] };
/**
 * (4.12.0) Toques em OUTROS apps. Permissão: touch.outside + serviço de acessibilidade "Quil: toques fora do app". O usuário aperta Iniciar num painel
 * do Quil, com o outro app aberto. Recusa senhas, bancos, pagamentos, instalação e Configurações. O texto lido da tela nunca chega ao seu app. [testado no emulador]
 */
interface QuilTouch {
  status(): Promise<{ enabled: boolean; running: boolean; app: string | null }>;
  prepare(o: { name?: string; steps: TouchStep[]; repeat?: number; pause?: number; /** Só nestes pacotes. */ apps?: string[];
    onevent?: (type: 'started' | 'step' | 'stopped' | 'refused' | 'closed', d: { reason?: string; message?: string; package?: string; index?: number; loop?: number; loops?: number; text?: string }) => void }): Promise<{ name: string; steps: string[]; stop(): Promise<any> }>;
  stop(): Promise<any>;
}
/** (4.5.0) Tela adaptativa (medidas em dp). Sem permissão: só a janela do próprio app. Não na janela flutuante. [testado no emulador] */
interface QuilDisplay {
  info(): Promise<DisplayInfo>;
  /** Brilho só desta janela (0–1); null volta ao do sistema. */
  brightness(value: number | null): Promise<any>;
  refreshRate(hz: number): Promise<{ refreshRate: number }>;
  /** Área do recorte da câmera em tela cheia (Quil.screen.immersive). Android 9+ ('always': 11+). */
  cutout(mode: 'default' | 'shortEdges' | 'never' | 'always'): Promise<any>;
  onChange(fn: (info: DisplayInfo) => void): Promise<{ sid: string; close(): Promise<boolean> }>;
  /** Controles: navigator.getGamepads do WebView não viu o controle no teste (emulador). Enquanto aberto, os botões vêm por aqui. [testado no emulador] */
  gamepad(fn: (type: 'button' | 'axes', d: { device: number; button?: string; code?: number; pressed?: boolean; axes?: Record<string, number> }) => void):
    Promise<{ sid: string; gamepads: { id: number; name: string }[]; close(): Promise<boolean> }>;
  /**
   * (4.12.0) Janela compacta (picture-in-picture), por cima dos outros apps e sem permissão. A página não recebe toques enquanto compacta: use
   * actions (até 3). auto: entra sozinha quando o usuário sai do app; enter: false só prepara. [testado no emulador]
   */
  pip(o?: { aspect?: [number, number]; auto?: boolean; enter?: boolean;
    actions?: { id: string; title: string; icon: 'play' | 'pause' | 'next' | 'previous' | 'forward' | 'rewind' | 'close' | 'add' | 'send' | 'mic' | 'camera' | 'info' }[] }): Promise<any>;
  /** (4.12.0) fn('mode', {active, width, height}) e fn('action', {id}). */
  onPip(fn: (type: 'mode' | 'action', d: { active?: boolean; width?: number; height?: number; id?: string }) => void): Promise<{ supported: boolean; active: boolean; stop(): Promise<any> }>;
}
/** (4.8.0) Zoom seletivo: só o elemento marcado amplia; a moldura, os menus, os botões e os campos mantêm a escala. */
interface ZoomOptions {
  /** Menor escala (padrão 1). */ min?: number;
  /** Maior escala (padrão 8). */ max?: number;
  /** O que amplia e se move: elemento ou seletor dentro da janela (padrão: o primeiro filho). Deve ocupar a janela no tamanho normal (ex.: width:100%). */
  content?: Element | string;
  /** Mostra os botões Ampliar, Reduzir e Restaurar (padrão true): a alternativa de um toque aos gestos de dois dedos (TalkBack, mouse). */
  controls?: boolean;
  /** Nome da área para leitores de tela. */ label?: string;
  /** A roda comum do mouse também amplia (Ctrl+roda sempre amplia). Padrão false: a roda comum rola a página. */ wheel?: boolean;
}
interface ZoomController {
  readonly element: Element; readonly content: Element;
  readonly scale: number; readonly x: number; readonly y: number;
  /** Dá a escala (entre min e max) mantendo o ponto {x, y} da janela parado; sem ponto, o centro. */
  zoomTo(scale: number, at?: { x: number; y: number }): ZoomController;
  reset(): ZoomController;
  /** Desloca o conteúdo em px da tela; só tem efeito ampliado. */
  pan(dx: number, dy: number): ZoomController;
  /** Avisa a cada mudança; devolve a função que cancela. O elemento também recebe o evento 'quil:zoom' (detail {scale, x, y}). */
  onChange(fn: (d: { scale: number; x: number; y: number }) => void): () => void;
  detach(): void;
}
/**
 * (4.8.0) Pinça, arrasto, toque duplo, Ctrl+roda e teclado (+ - 0 e setas) SÓ no elemento, sem tocar na escala do resto da página.
 * Declarativo: `<div data-quil-zoom data-quil-zoom-max="6"><img style="width:100%" src="..."></div>` (também -min, -content, -controls, -label, -wheel).
 * `touch-action: none` vale só nesse elemento: a rolagem e a seleção do restante do documento continuam. Quem já amplia sozinho
 * (Leaflet, PDF.js, Mapbox) não precisa disto: a escala fixa da página não atrapalha o zoom próprio deles.
 * O usuário pode liberar o zoom da PÁGINA inteira em Detalhes (acessibilidade); aí a pinça fora do componente também vale.
 */
interface QuilZoom {
  attach(el: Element, o?: ZoomOptions): ZoomController;
  /** O controle de um elemento que já tem zoom, ou null. */
  of(el: Element): ZoomController | null;
}
interface QuilTheme {
  dark: boolean; fontScale: number; animationScale: number; reduceMotion: boolean; contrast: number | null;
  /** Paleta do Material You (Android 12+). */
  dynamicColors: boolean;
  /** De onde vieram os papéis: paleta do sistema, cor do papel de parede (8.1–11) ou padrão do Quil. */
  source: 'system' | 'wallpaper' | 'default';
  /** Papéis do Material 3 já no claro/escuro atual (#RRGGBB). Fora do 'system' só primary, surface, onSurface e background. */
  roles: { primary: string; onPrimary?: string; primaryContainer?: string; onPrimaryContainer?: string; secondary?: string; onSecondary?: string;
    secondaryContainer?: string; tertiary?: string; surface: string; onSurface: string; surfaceVariant?: string; onSurfaceVariant?: string;
    outline?: string; background: string };
  /** accent1/2/3, neutral1/2 com os tons '0','10','50','100'...'1000' (Android 12+). */
  palette: Record<'accent1' | 'accent2' | 'accent3' | 'neutral1' | 'neutral2', Record<string, string>> | null;
  wallpaper: { primary: string; secondary: string | null; tertiary: string | null; supportsDarkText?: boolean; supportsDarkTheme?: boolean } | null;
  tv: boolean;
}
interface GestureInfo { x?: number; y?: number; dx?: number; dy?: number; velocity?: number; direction?: 'left' | 'right' | 'up' | 'down';
  edge?: 'left' | 'right' | 'top' | 'bottom' | null; scale?: number; pointerType?: string; }
/**
 * (4.5.1) Personalização: o tema do SISTEMA para o app seguir (só leitura: o Android não deixa apps mudarem o tema do
 * sistema) e gestos de toque. Sem permissão. [testado no emulador: paleta, CSS, troca do modo escuro sem recarregar,
 * gestos com toques reais]
 */
interface QuilCustomization {
  theme(): Promise<QuilTheme>;
  /** Avisa a cada mudança (modo escuro, fonte, cores ao trocar o papel de parede). */
  onChange(fn: (t: QuilTheme) => void): Promise<{ sid: string; theme: QuilTheme; close(): Promise<boolean> }>;
  /**
   * --quil-accent, --quil-on-accent, --quil-accent-container, --quil-secondary, --quil-tertiary, --quil-surface, --quil-on-surface,
   * --quil-surface-variant, --quil-outline, --quil-background, --quil-font-scale; color-scheme; data-quil-dark e
   * data-quil-reduce-motion. live (padrão true) acompanha as mudanças.
   */
  applyCss(o?: { element?: HTMLElement; prefix?: string; live?: boolean }): Promise<{ theme: QuilTheme; close(): Promise<any> }>;
  /**
   * Eventos de ponteiro do navegador (nada nativo). touch-action: só swipeLeft/Right -> 'pan-y'; só swipeUp/Down -> 'pan-x';
   * swipe, pinch ou os dois eixos -> 'none' (o elemento deixa de rolar). Com doubleTap, o tap espera doubleTapMs.
   */
  gestures(el: Element, handlers: { tap?(g: GestureInfo): void; doubleTap?(g: GestureInfo): void; longPress?(g: GestureInfo): void;
    swipe?(g: GestureInfo): void; swipeLeft?(g: GestureInfo): void; swipeRight?(g: GestureInfo): void; swipeUp?(g: GestureInfo): void;
    swipeDown?(g: GestureInfo): void; pinch?(g: GestureInfo): void; pinchEnd?(g: GestureInfo): void },
    o?: { swipeDistance?: number; swipeVelocity?: number; longPressMs?: number; doubleTapMs?: number; slop?: number; edge?: number;
      preventScroll?: boolean; touchAction?: string }): { destroy(): void };
}
interface AppWidgetProvider { provider: string; label: string; app: string; minWidth: number; minHeight: number; resizable: boolean; configurable: boolean; }
/**
 * (4.5.0) Widgets REAIS de outros apps dentro deste app (como numa tela inicial). Permissão widgets.host. O Android pede
 * autorização para cada widget; a tela de configuração dele abre se existir. Ficam numa camada nativa por cima da página,
 * nas posições em pixels CSS que a página informa (attach() acompanha um elemento). Erros: cancelled, not_found,
 * unavailable_floating. [testado no emulador]
 */
interface QuilAppWidgets {
  providers(): Promise<AppWidgetProvider[]>;
  add(provider: string, o?: { skipConfigure?: boolean }): Promise<{ widgetId: number; info: AppWidgetProvider | null }>;
  place(widgetId: number, rect: { x: number; y: number; width: number; height: number; visible?: boolean }): Promise<any>;
  attach(widgetId: number, el: Element): { sync(): void; detach(): Promise<any> };
  list(): Promise<{ widgetId: number; provider: string; available: boolean; info: AppWidgetProvider | null }[]>;
  remove(widgetId: number): Promise<boolean>;
}
interface OtherNotification { key: string; package: string; app: string; title: string | null; text: string | null; subText: string | null; bigText: string | null;
  postTime: number; ongoing: boolean; clearable: boolean; category: string | null; group: string | null; media: boolean; }
/** (4.5.0) Notificações de OUTROS apps (nunca as do Quil). Permissão notifications.read + acesso a notificações. [testado no emulador] */
interface QuilNotificationListener {
  status(): Promise<{ granted: boolean; connected: boolean; quilPermission: string }>;
  list(): Promise<OtherNotification[]>;
  dismiss(key: string): Promise<boolean>;
  subscribe(fn: (type: 'posted' | 'removed' | 'revoked', n: OtherNotification) => void): Promise<{ sid: string; close(): Promise<boolean> }>;
}
interface QuilWallpaper {
  info(): Promise<{ supported: boolean; allowed: boolean; lockScreen: boolean }>;
  /** Permissão wallpaper. image: Blob, bytes, data: URL ou caminho do pacote. crop (4.5.0): área em pixels da imagem original. [testado: home, recorte] */
  set(image: Bytes | string, o?: { target?: 'home' | 'lock' | 'both'; crop?: { x: number; y: number; width: number; height: number } }): Promise<{ target: string }>;
  /** (4.5.0) Prévia e recorte na tela do Android; o usuário aplica lá. Permissão wallpaper. [testado na 4.5.1: abre o recortador do Android] */
  preview(image: Bytes | string): Promise<boolean>;
  /**
   * (4.5.0) Papel de parede animado por shader GLSL ES 1.0, formato Shadertoy: `void mainImage(out vec4 cor, in vec2 pixel)`
   * com `iTime`, `iResolution`, `iTouch`, `iOffset`. Confere a compilação (erro bad_shader), confirmação no Quil e prévia do
   * Android. Para quando não aparece. Um por vez. Permissão wallpaper. [compilação e motor testados no emulador]
   */
  live: {
    status(): Promise<{ active: boolean; mine: boolean; supported: boolean }>;
    set(o: { shader: string; fps?: number }): Promise<{ active: boolean }>;
    clear(): Promise<boolean>;
  };
}
interface LockMethodInfo { supported: boolean; active: boolean; /** a digital continua valendo depois do bloqueio */ biometricAfter: boolean }
interface QuilLockscreen {
  status(): Promise<{ locked: boolean; secure: boolean; canLock: boolean; lockAccess: boolean; replaceable: false; note: string;
    methods: { accessibility: LockMethodInfo; deviceAdmin: LockMethodInfo } }>;
  /** Permissão lockscreen: mostra o app sobre a tela de bloqueio, sem desbloquear. [testado] */
  show(on?: boolean, o?: { turnScreenOn?: boolean }): Promise<{ on: boolean }>;
  /** O usuário desbloqueia de verdade (PIN, digital). */
  requestUnlock(): Promise<boolean>;
  /**
   * Apaga e bloqueia a tela agora. Permissão lockscreen.lock + um acesso especial do Quil. o.method:
   * - 'accessibility' (Android 9+): como o botão liga/desliga; a digital continua valendo (medido: strongAuthRequired=0x0);
   * - 'deviceAdmin': o Android passa a exigir PIN/senha no próximo desbloqueio (medido: strongAuthRequired=0x2);
   * - 'auto' (padrão): acessibilidade se ligada; senão administrador se ligado; senão pede a acessibilidade (9+).
   * Sem o acesso: abre a tela do Android e falha com android_special_permission_needed. No máximo 1 a cada 10 s
   * (rate_limited). [testado no emulador com PIN e digital]
   */
  lock(o?: { method?: 'auto' | 'accessibility' | 'deviceAdmin' }): Promise<boolean>;
  /** Como lock, com o método usado. */
  lockDetailed(o?: { method?: 'auto' | 'accessibility' | 'deviceAdmin' }): Promise<{ locked: true; method: 'accessibility' | 'deviceAdmin'; biometricAfter: boolean }>;
}
interface QuilTiles {
  /** Permissão tiles: até 3 blocos do Quil. Toque = abre o app com Quil.app.onLaunch(action). add: pede ao Android para pôr o bloco (13+). [testado sem tocar] */
  set(o: { label: string; subtitle?: string; action?: string; active?: boolean; slot?: 1 | 2 | 3; add?: boolean }): Promise<{ slot: number; added?: boolean }>;
  remove(slot: number): Promise<boolean>;
  list(): Promise<{ tiles: { slot: number; label: string; subtitle: string; action: string; active: boolean }[]; free: number[] }>;
}

// ====================================================================== arquivos e banco

interface FileInfo { handle: string; name: string; size: number; mime: string; }

interface QuilFiles {
  /** Seletor do Android. Permissão: storage.files. Erro: cancelled devolve lista vazia. [testado] */
  pick(o?: { accept?: string[]; multiple?: boolean }): Promise<FileInfo[]>;
  /** Lê em pedaços e fecha o handle. [testado] */
  read(info: FileInfo, o?: { onProgress?: (lidos: number, total: number) => void }): Promise<File>;
  readText(info: FileInfo): Promise<string>;
  /** Libera um handle que não será lido. */
  close(info: FileInfo): Promise<any>;
  /** Grava em Download/<app>/ (ou dialog:true = "Salvar como"). Permissão: storage.files. [testado] */
  save(data: Bytes, o?: { name?: string; mime?: string; dialog?: boolean }): Promise<{ path: string | null }>;
  /**
   * (4.12.0) A pessoa escolhe uma pasta; o app lê, cria, grava e apaga SÓ dentro dela, enquanto estiver aberto (ao reabrir, pede de novo).
   * O mesmo que o padrão showDirectoryPicker(). Cancelar rejeita com AbortError. Permissão: storage.files. [testado no emulador]
   */
  pickFolder(o?: { mode?: 'read' | 'readwrite' }): Promise<FileSystemDirectoryHandle>;
}

type Scope = { scope?: 'private' | 'all' };

interface QuilFs {
  // Escopo 'private' (padrão): pasta do app, sem permissão, cota 16 GB. Escopo 'all': caminho absoluto /storage/..., permissão
  // storage.all + "Acesso a todos os arquivos" (Android 11+). Erros: not_found, bad_path, path_blocked, quota_exceeded, no_space.
  list(path?: string, o?: Scope): Promise<{ entries: { name: string; isDir: boolean; size: number; mtime: number }[]; truncated: boolean }>;
  stat(path: string, o?: Scope): Promise<{ exists: boolean; name?: string; isDir?: boolean; size?: number; mtime?: number }>;
  exists(path: string, o?: Scope): Promise<boolean>;
  mkdir(path: string, o?: Scope): Promise<any>;
  remove(path: string, o?: Scope & { recursive?: boolean }): Promise<{ removed: boolean }>;
  rename(from: string, to: string, o?: Scope): Promise<any>;
  usage(): Promise<{ privateBytes: number; quotaBytes: number; freeBytes: number; urlPrefix: string }>;
  /** URL (/_quil/data/...) para <img>, <video>, fetch, WASM; suporta Range. Só escopo private. Síncrona. */
  url(path: string): string;
  readBlob(path: string, o?: Scope): Promise<File>;
  readBytes(path: string, o?: Scope): Promise<Uint8Array>;
  readText(path: string, o?: Scope): Promise<string>;
  readJSON(path: string, o?: Scope): Promise<any>;
  /** Cria/substitui (append:true acrescenta). Cria pastas. [testado] */
  writeFile(path: string, data: Bytes, o?: Scope & { append?: boolean }): Promise<any>;
  writeText(path: string, text: string, o?: Scope & { append?: boolean }): Promise<any>;
  writeJSON(path: string, value: Json, o?: Scope): Promise<any>;
}

interface Database {
  id: string; name: string;
  /** (4.0.0) true se o arquivo é cifrado (SQLCipher). */ encrypted: boolean;
  exec(sql: string, params?: any[]): Promise<{ changes: number; lastInsertId: number | null }>;
  query(sql: string, params?: any[], o?: { maxRows?: number }): Promise<Record<string, any>[]>;
  queryRaw(sql: string, params?: any[], o?: { maxRows?: number }): Promise<{ columns: string[]; rows: any[][]; truncated: boolean }>;
  get(sql: string, params?: any[]): Promise<Record<string, any> | null>;
  /** Vários comandos numa transação (padrão). */
  batch(statements: (string | { sql: string; params?: any[]; query?: boolean })[], o?: { transaction?: boolean }): Promise<any[]>;
  /**
   * (4.12.0) Transação em que você lê, decide e grava: fn recebe tx (exec, query, queryRaw, get). Se fn falhar, NADA fica gravado. [testado]
   * As outras chamadas do mesmo banco esperam a transação acabar: dentro de fn use só tx.
   */
  transaction<T>(fn: (tx: Pick<Database, 'exec' | 'query' | 'queryRaw' | 'get'>) => Promise<T>): Promise<T>;
  /** (4.12.0) O mesmo à mão; esquecer o commit desfaz tudo ao fechar o banco. Prefira transaction(). */
  begin(): Promise<any>; commit(): Promise<any>; rollback(): Promise<any>;
  close(): Promise<any>;
}

interface QuilSql {
  /** SQLite do Android (FTS4, JSON1). Um comando por chamada; ATTACH, load_extension e PRAGMAs perigosos são bloqueados. [testado] */
  /** (4.0.0) {encrypted: true}: arquivo cifrado com AES-256 (SQLCipher) e chave guardada pelo Android Keystore, só deste
   *  aparelho e app; {password}: cifrado com a senha (8+ caracteres), portável. Banco comum aberto como cifrado (ou o contrário)
   *  falha com wrong_key. [testado] */
  open(name: string, o?: { readOnly?: boolean; encrypted?: boolean; password?: string }): Promise<Database>;
  list(): Promise<{ name: string; size: number }[]>;
  delete(name: string): Promise<any>;
}

// ====================================================================== rede

type NetInit = { method?: string; headers?: Record<string, string> | Headers; body?: any; timeout?: number; redirect?: 'follow' | 'manual' | 'error' };

interface QuilHttp {
  /**
   * fetch SEM CORS. Permissão pelo DESTINO: network.internet (só https), network.local, network.loopback (localhost).
   * Resposta até 16 MB; corpo até ~700 KB. Erros: network_blocked, cleartext_blocked, timeout, network_error. [testado]
   */
  fetch(url: string, init?: NetInit): Promise<Response>;
  /** Resposta em fluxo (SSE, IA, arquivos até 256 MB). init.signal cancela. Máx. 4 por app. [testado] */
  stream(url: string, init?: NetInit & { signal?: AbortSignal }): Promise<Response>;
  /** Server-Sent Events; resolve quando o servidor encerra. [testado] */
  sse(url: string, init: NetInit & { signal?: AbortSignal }, onEvent: (e: { event: string; data: string; id?: string }) => void): Promise<void>;
}

interface QuilDownload {
  /**
   * Download grande para fs privado (path) ou Download/<app>/ (downloadName, exige storage.files). Retoma o .part só
   * se for o mesmo URL e o servidor mandar ETag/Last-Modified (ou houver sha256); senão recomeça. Confere sha256,
   * progresso a cada 250 ms; continua em segundo plano só se `background` já estiver permitido. [testado]
   * done rejeita com: integrity, http_error, no_space, network_error (e.resumable), cancelled.
   */
  start(url: string, o: { path?: string; downloadName?: string; scope?: 'private' | 'all'; sha256?: string; headers?: Record<string, string>; resume?: boolean; maxBytes?: number; timeout?: number; onProgress?: (bytes: number, total: number) => void }): Promise<{ sid: string; done: Promise<{ path: string; bytes: number; sha256: string }>; cancel(): Promise<any> }>;
  /** Apaga o parcial de um download. */
  discard(path: string, o?: Scope): Promise<any>;
}

interface Socket extends Emitter { sid: string; send(data: Bytes): Promise<any>; close(): Promise<any>; }

interface QuilWs {
  /** Resolve ao abrir. on('message', ev => ev.data), on('close', ev => ev.code), on('error'). ws:// só local/loopback. [testado] */
  connect(url: string, o?: { headers?: Record<string, string> }): Promise<Socket & { url: string; readyState: number; protocol?: string }>;
}

interface TcpConn extends Emitter { sid: string; send(data: Bytes): Promise<any>; close(): Promise<any>; remote?: string; remotePort?: number; tls?: { protocol: string; cipher: string; peerSha256: string }; }

interface QuilTcp {
  /** TCP cliente; tls:true valida cadeia e nome (ou só o certificado pinnedSha256). on('data', Uint8Array), on('close'). [testado] */
  connect(host: string, port: number, o?: { timeout?: number; tls?: boolean; serverName?: string; pinnedSha256?: string }): Promise<TcpConn>;
  /** Servidor TCP (1024-65535, 0 = automática). Permissão: network.server; lanOnly:false pede confirmação. s.on('connection', c => c.on('data', ...)). [testado] */
  listen(port: number, o?: { lanOnly?: boolean }): Promise<Emitter & { sid: string; port: number; urls: string[]; close(): Promise<any> }>;
}

interface QuilUdp {
  /** Permissão: network.local. group = endereço multicast para entrar. on('message', {host, port, data}). [parcial: multicast não validado] */
  open(o?: { port?: number; broadcast?: boolean; group?: string }): Promise<Emitter & { sid: string; port: number; send(host: string, port: number, data: Bytes): Promise<any>; broadcast(port: number, data: Bytes): Promise<{ sent: number }>; close(): Promise<any> }>;
}

interface QuilNet {
  /** Interfaces e endereços da rede local (sem permissão). */
  info(): Promise<{ interfaces: any[]; lanAddresses: string[] }>;
  /** Consulta DNS. Permissão: network.internet (network.local para nomes .local). Erro: network_error. [testado] */
  resolve(host: string): Promise<{ address: string; family: 4 | 6; scope: 'public' | 'lan' | 'reserved' }[]>;
}

interface QuilDiscovery {
  /** mDNS/DNS-SD. fn('found'|'lost'|'error', {name,type,host,port,attributes}). Permissão: network.local. [testado no emulador] */
  browse(type: string, fn: (event: string, service: any) => void): Promise<Stoppable>;
  /** Anuncia um serviço. Permissões: network.server + network.local. */
  advertise(o: { type: string; port: number; name?: string; attributes?: Record<string, string> }): Promise<{ sid: string; name: string; stop(): Promise<any> }>;
}

interface MqttClient extends Emitter {
  /** on('message', {topic, payload: Uint8Array, text, retain, qos}), on('close'). */
  subscribe(topic: string, qos?: 0 | 1): Promise<number>;
  unsubscribe(topic: string): Promise<any>;
  /** objetos viram JSON. QoS 1 espera o PUBACK. */
  publish(topic: string, data: any, o?: { qos?: 0 | 1; retain?: boolean }): Promise<any>;
  end(): Promise<any>;
}

interface QuilMqtt {
  /** MQTT 3.1.1 sobre Quil.tcp (1883, ou 8883 com tls). Permissão pelo destino. [parcial: testado contra broker de teste] */
  connect(o: { host: string; port?: number; tls?: boolean; pinnedSha256?: string; clientId?: string; username?: string; password?: string; keepAlive?: number; will?: { topic: string; payload?: string; qos?: 0 | 1; retain?: boolean } }): Promise<MqttClient>;
}

// ====================================================================== servidor

interface ServerRequest { rid: string; method: string; path: string; query: string; headers: Record<string, string>; remote: string; body: Uint8Array; text(): string; json(): any; params(): URLSearchParams; }
interface ServerResponse { status(code: number): ServerResponse; header(name: string, value: string): ServerResponse; send(data: string | Bytes): Promise<any>; json(obj: any): Promise<any>; html(text: string): Promise<any>; file(privatePath: string): Promise<any>; end(): Promise<any>; readonly finished: boolean; }
interface WsClient { id: string; path?: string; query?: string; headers?: Record<string, string>; send(data: Bytes): Promise<any>; close(code?: number): Promise<any>; }
interface Server extends Emitter {
  sid: string; port: number; urls: string[]; lanOnly: boolean; tls: boolean; fingerprint?: string;
  /** (4.12.0) Nome `.local` publicado na rede (null se não pediu, ou se outro aparelho já usa o nome). */
  hostname: string | null;
  /** (4.12.0) Testa cada endereço de verdade, a partir deste aparelho. Só entregue ao usuário os que têm ok: true. */
  check(): Promise<{ url: string; ok: boolean; error?: string }[]>;
  /** (4.12.0) QR do melhor endereço (o da rede, não o 127.0.0.1): {url, svg, width, height, rows}. path: '/?token=...' */
  qr(o?: { path?: string }): Promise<{ url: string; svg: string; width: number; height: number; rows: string[] }>;
  /** Eventos: 'request', 'close' e (4.12.0) 'network' {urls} quando o Wi-Fi muda. */
  stop(): Promise<any>;
  info(): Promise<{ port: number; urls: string[]; hostname: string | null; websockets: number; requests: { t: number; method: string; path: string; status: number; remote: string }[] }>;
  ws: { send(cid: string, data: Bytes): Promise<any>; broadcast(data: Bytes, o?: { except?: string }): Promise<{ sent: number }>; close(cid: string, code?: number): Promise<any> };
}

interface QuilServer {
  /**
   * Servidor HTTP/1.1 + WebSocket no aparelho; tls:true = HTTPS com certificado próprio (mostre fingerprint).
   * Permissão: network.server. lanOnly (padrão true); false pede confirmação ao usuário e só aceita a internet com
   * network.internet permitida. Limites: corpo 2 MB por padrão (até 16 MB com maxBody), 96 conexões, 600 pedidos/10 s por IP. [testado]
   */
  start(o: {
    port?: number;
    /** (4.12.0) Nome do servidor dentro do app: sem `port`, a porta usada fica guardada por nome e volta igual na próxima vez. */ name?: string;
    /** (4.12.0) 'caixa' publica http://caixa.local:PORTA na rede: o endereço continua o mesmo quando o IP muda. */ hostname?: string;
    /** (4.12.0) O aparelho mudou de rede: {urls} novos. */ onnetwork?: (d: { urls: string[] }) => void;
    lanOnly?: boolean; root?: string; spa?: boolean; dynamic?: boolean; token?: string; cors?: boolean | string; maxBody?: number; websocket?: boolean; allowOrigins?: string[]; tls?: boolean;
    onrequest?: (req: ServerRequest, res: ServerResponse) => any;
    ws?: { onopen?: (c: WsClient, info: any) => void; onmessage?: (c: WsClient, data: string | Uint8Array) => void; onclose?: (c: WsClient) => void };
  }): Promise<Server>;
}

// ====================================================================== Linux (máquina virtual ou nativo) e shell
// Qual Linux responde (V5): app com permissão "linux" -> máquina virtual (Alpine x86 isolado, sem Termux);
// só "termux" -> LINUX NATIVO do Quil (Alpine que vem no app, proot próprio, na velocidade do processador, identidade do
// Quil) SE o usuário ligou o Modo de código confiável em Ajustes; senão a máquina virtual com os caminhos do Termux.
// O app Termux nunca é usado. Guias: references/runtimes/linux.md e references/runtimes/termux.md.

interface ExecResult { ok: boolean; exitCode: number; stdout: string; stderr: string; stdoutLength?: number; stderrLength?: number; truncated: boolean; timedOut?: boolean; detached?: boolean; durationMs?: number;
  /** 'internal' = Termux interno (4.5.0); 'quil' = Linux interno. */ backend?: 'quil' | 'internal'; /** (4.5.0) Termux interno: rodou com rede? */ network?: boolean; ms?: number;
  /** (4.3.0) Quil.python: motor usado. */ engine?: 'native' | 'linux'; }

interface ShellProcess extends Emitter {
  sid: string;
  /** on('stdout'|'stderr', texto), on('exit', info) */
  write(data: Bytes): Promise<any>;
  end(): Promise<any>;
  kill(): Promise<any>;
  done: Promise<{ exitCode: number; timedOut: boolean; truncated: boolean; killed: boolean; error?: string }>;
}

interface QuilShell {
  /**
   * sh + utilitários do Android num processo ISOLADO (sem arquivos, sem rede, sem dados). Permissão: shell.sandbox.
   * Limites: saída 4 MB, 4 processos, tempo padrão 20 s. Erros: busy, sandbox_error, cancelled. [testado]
   */
  exec(command: string, o?: { stdin?: Bytes; timeout?: number; binary?: boolean }): Promise<ExecResult>;
  spawn(command: string, o?: { stdin?: Bytes; eof?: boolean; timeout?: number; binary?: boolean }): Promise<ShellProcess>;
  /** Nomes em /system/bin. */
  commands(): Promise<string[]>;
}

type RunOptions = { stdin?: Bytes; cwd?: string; timeout?: number; detached?: boolean; args?: string[];
  /** Linux interno e Termux interno */ env?: Record<string, string>; signal?: AbortSignal; onStdout?: (b: Uint8Array) => void; onStderr?: (b: Uint8Array) => void;
  /** Linux do Quil: 'auto' (padrão: o nativo com o Modo de código confiável ligado, senão a máquina virtual), 'internal' (nativo) ou 'linux' (máquina virtual); 'external' (antigo) = 'auto'. */
  backend?: TermuxBackend;
  /** (4.5.0) só Termux interno: pede network.internet agora (sem isto, usa o estado atual da permissão). */ network?: boolean;
  /** (4.8.0) só Termux interno: roda SEM rede nesta execução mesmo que o app tenha a permissão (o Android bloqueia o acesso à internet do processo). */ offline?: boolean;
  /** (4.5.0) só Termux interno: stdout/stderr como Uint8Array. */ binary?: boolean;
  /** só app Termux */ background?: boolean; label?: string; sessionAction?: 0 | 1 | 2 | 3 };

type TermuxBackend = 'auto' | 'external' | 'internal' | 'linux';

interface TermuxInternalStatus { available: boolean; installed: boolean; bootstrap: string; installedBootstrap: string | null; proot: string; abi: string;
  /** (4.13.0) 'quil' = o Linux do Quil (Alpine, musl, apk); 'termux' = quem ainda usa o ambiente instalado antes da 4.13 (bionic, dpkg). */ environment: 'quil' | 'termux'; packages: 'apk' | 'dpkg'; libc: 'musl' | 'bionic';
  /** (4.13.0) 'kernel' = o núcleo do Android impede os programas deste app de ler os outros apps (Linux 5.19 ou mais novo); 'none' = só a tradução de caminhos. */ barrier: 'kernel' | 'none';
  /** (4.13.0) */ canMigrate?: boolean; oldKept?: boolean;
  /** o usuário já confirmou o risco para este app */ consent: boolean; running: number; prefix: string; home: string; }

interface TermuxProcess extends LinuxProcess { sid: string; pid: number; network: boolean; backend: 'internal';
  /** (4.13.0) O OpenGL deste programa sai pela GPU do aparelho? Se não, gpuReason diz por quê. */ gpu: boolean; gpuReason?: string;
  /** kill() = SIGKILL no grupo; kill('SIGINT' | 'SIGTERM' | 'SIGHUP' | número) envia o sinal. */
  kill(signal?: number | 'SIGINT' | 'SIGTERM' | 'SIGHUP' | 'SIGQUIT' | 'SIGKILL'): Promise<any>; }

interface QuilTermuxInternal {
  /**
   * Linux nativo do Quil (Quil Native Linux Engine). Sem permissão. available = veio para este processador (arm64-v8a,
   * armeabi-v7a, x86_64, x86). trustedMode = o usuário ligou o Modo de código confiável em Ajustes (sem ele nada roda
   * aqui); everyRun = o usuário pediu confirmação a cada execução. [testado em x86_64]
   */
  status(): Promise<TermuxInternalStatus>;
  /**
   * Prepara: exige o Modo de código confiável (erro trusted_mode_off; só o usuário liga, em Ajustes), termux em PERMITIR
   * (não "só desta vez"; erro termux_internal_needs_allow) e, na primeira vez (ou a cada execução, se o usuário pediu), a
   * confirmação do risco pelo usuário (erro cancelled se recusar); instala sem internet o Linux que vem no Quil (Alpine, ~70 MB).
   * Chamado sozinho no primeiro run. Permissão: termux. [testado]
   */
  install(): Promise<TermuxInternalStatus & { alreadyInstalled: boolean; ms: number }>;
  /** Apaga os pacotes (e, com {home:true}, a pasta pessoal). O usuário confirma. [implementado] */
  reset(o?: { home?: boolean }): Promise<TermuxInternalStatus>;
  usage(): Promise<{ usrBytes: number; homeBytes: number; cacheBytes: number }>;
  /** Processo em fluxo; {pty:true, cols, rows} = terminal real. Sem command com pty: bash -l. [testado] */
  /** gpu (4.13.0): o OpenGL do programa vai para a GPU do aparelho (Mesa virpipe + um servidor isolado do Quil); veja proc.gpu. */
  spawn(command: string | null, args?: string[], o?: RunOptions & { pty?: boolean; cols?: number; rows?: number; eof?: boolean; gpu?: boolean }): Promise<TermuxProcess>;
  /** (4.13.0) Passa do ambiente do Termux (até a 4.12) para o Linux do Quil: copia e confere os arquivos, reinstala os pacotes, refaz os venvs. dryRun só testa. O antigo fica guardado. [testado] */
  migrate(o?: { dryRun?: boolean; network?: boolean }): Promise<{ ok: boolean; files: number; packages: string[]; missing: string[]; venvs: any[]; rebuild: string[]; activated: boolean }>;
  /** (4.13.0) Volta ao ambiente antigo, que ficou inteiro. */
  rollback(): Promise<any>;
  /** (4.13.0) Apaga o ambiente antigo depois da passagem (o usuário confirma). */
  forgetOld(): Promise<{ freedBytes: number }>;
  processes(): Promise<{ id: string; label: string; pid: number; startedAt: number; network: boolean; service: string | null }[]>;
}

/**
 * V5: o app Termux NUNCA é usado (nem procurado: o Quil não tem permissão para isso). Quil.termux leva aos motores do
 * próprio Quil: 'internal' = Linux nativo (desde a 4.13.0 um Alpine próprio, com pacotes da Alpine por apk; identidade do Quil; só com
 * o Modo de código confiável que o usuário liga em Ajustes) ou 'linux' = máquina virtual isolada com os caminhos do Termux.
 * NÃO recomende instalar o app Termux: ele não é usado.
 */
interface QuilTermux {
  /** Qual motor o app usaria (sem permissão). installed é sempre false e externalApp 'not_used' (compatibilidade). */
  status(): Promise<{ installed: false; version: null; androidPermission: false; externalApp: 'not_used'; quilPermission: string;
    trustedMode: boolean; backend: 'internal' | 'linux'; internal: TermuxInternalStatus; fallback: 'internal' | 'quil' }>;
  /** O que falta para o motor do Quil (nada é configurado em outro app). Permissão: termux. [testado] */
  setup(): Promise<{ installed: false; androidPermission: false; command: ''; trustedMode: boolean; steps: string[]; fallback: 'internal' | 'quil' }>;
  /** Sempre false: não há app externo para abrir (use Quil.linux.terminal). */
  open(): Promise<false>;
  /** Qual motor um pedido usaria. 'external' (versões antigas) vale como 'auto'. */
  backend(requested?: TermuxBackend): Promise<'internal' | 'linux'>;
  /**
   * Executa um programa (nome em $PREFIX/bin ou /system/bin, caminho absoluto, ~/ ou $PREFIX/).
   * Linux nativo: saídas até 16 MB cada; env, network e binary; comando ausente = exitCode 127; sem network.internet o
   * sistema recusa sockets de rede (EACCES) e não há DNS. Erros: trusted_mode_off, termux_internal_needs_allow, cancelled,
   * termux_install_failed, busy, unsupported. [testado no emulador x86_64]
   * backend 'linux': máquina virtual com os caminhos do Termux e `pkg` -> `apk` (permissão linux). [testado]
   */
  run(command: string, args?: string[], o?: RunOptions): Promise<ExecResult>;
  /** {ready, backend} ou {ready:false, code, message}. backend: 'internal' = Linux nativo; 'quil' = máquina virtual. */
  check(o?: RunOptions): Promise<{ ready: boolean; backend?: 'quil' | 'internal'; code?: string; message?: string }>;
  /** Linux nativo do Quil (Quil Native Linux Engine). */
  internal: QuilTermuxInternal;
}

interface QuilLinuxServices {
  /**
   * Roda `command` (bash) em segundo plano, com pid e log (~/quil/<id>/services/<nome>.log). App Termux e Linux interno:
   * nohup + arquivo de pid. Termux interno: processo próprio acompanhado pelo Quil (o: {cwd, env, network}); termina com
   * o processo do Quil e com a revogação de termux. [testado no Termux interno]
   */
  start(name: string, command: string, o?: { cwd?: string; env?: Record<string, string>; network?: boolean }): Promise<{ name: string; state: 'started' | 'running'; pid: number }>;
  status(name: string): Promise<{ name: string; running: boolean; pid: number | null }>;
  logs(name: string, lines?: number): Promise<string>;
  stop(name: string): Promise<{ name: string; stopped: boolean }>;
  list(): Promise<{ name: string; pid: number }[]>;
}

interface LinuxInfo { /** 'termux-internal' (4.5.0): só termux declarado, sem o app Termux. */ backend: 'quil' | 'termux' | 'termux-internal'; termuxCompat: boolean; engine: string; distro: string; arch: string; diskBytes: number; memoryMb: number; minMemoryMb: number; maxMemoryMb: number;
  state: 'stopped' | 'loading' | 'booting' | 'running' | 'stopping'; info: LinuxBoot | null; }
interface LinuxBoot { kernel: string; alpine: string; python: string; memoryMb: number; network: boolean; persist: boolean; bootMs: number; systemReplaced: boolean; }
interface LinuxProcess extends Emitter {
  /** on('stdout'|'stderr'|'data', Uint8Array), on('exit', {exitCode, signal, durationMs, timedOut}) */
  write(data: Bytes): Promise<any>; end(): Promise<any>; kill(signal?: number): Promise<any>; resize(cols: number, rows: number): Promise<any>;
  done: Promise<{ exitCode: number; signal: number | null; durationMs: number; timedOut: boolean }>;
}
interface LinuxStats { memory: { total: number; available: number }; disk: { total: number; free: number }; load: number[]; uptime: number;
  tasks: { id: number; pid: number; cmd: string; pty: boolean }[]; processes: { pid: number; ppid: number; state: string; name: string; cmd: string; cpuMs: number; rss: number }[];
  storage: { system: number; data: number }; }

interface LinuxExposure extends Emitter {
  /** on('connection', {remote, remotePort}), on('close') */
  port: number; urls: string[]; vmPort: number; connections(): number; close(): Promise<void>;
}

interface QuilLinuxConsole {
  on(fn: (b: Uint8Array) => void): void;
  off(fn: (b: Uint8Array) => void): void;
  send(data: Bytes): Promise<any>;
}

/** (4.12.0) Uma distribuição Linux completa. Os comandos têm o mesmo formato de Quil.linux.run. */
interface LinuxDistro {
  name: string; id: string; label: string; manager: 'apt' | 'apk' | 'dnf' | 'pacman' | 'zypper' | 'xbps' | null; arch: string;
  run(program: string, args?: string[], o?: RunOptions): Promise<ExecResult>;
  /** Script sh; o.args chegam como $1, $2... Nunca monte o texto com dados de fora. */
  sh(script: string, o?: RunOptions): Promise<ExecResult>;
  /** PTY já dentro da distribuição, no mesmo formato de Quil.linux.spawn; ligue num xterm.js. */
  terminal(o?: { command?: string; cols?: number; rows?: number; cwd?: string; env?: Record<string, string>; network?: boolean }): Promise<LinuxProcess>;
  /** Pelo gerenciador da própria distribuição (apt, dnf, apk, pacman...). */
  install(packages: string[], o?: { onoutput?: (text: string) => void; timeout?: number; signal?: AbortSignal }): Promise<any>;
  uninstall(packages: string[], o?: any): Promise<any>;
  update(o?: any): Promise<any>;
  search(word: string, o?: any): Promise<string>;
  readFile(path: string, o?: { maxBytes?: number }): Promise<Uint8Array>;
  writeFile(path: string, data: Bytes): Promise<any>;
  /** Programas que ficam rodando (servidor, banco); acompanhados e encerrados pelo Quil. */
  services: { start(name: string, command: string, o?: { cwd?: string; env?: Record<string, string>; network?: boolean }): Promise<any>; status(name: string): Promise<any>; logs(name: string, lines?: number): Promise<string>; stop(name: string): Promise<any> };
  usage(): Promise<number>;
  /** Apaga a distribuição inteira (o usuário confirma). */
  remove(): Promise<any>;
}
interface QuilDistro {
  /**
   * Abre uma distribuição, instalando na primeira vez (o usuário confirma). id: 'ubuntu', 'ubuntu-24.04', 'debian', 'alpine', 'fedora', 'arch',
   * 'opensuse', 'kali', 'void' ou um id de available(). url + sha256: imagem .tar.gz/.tar.xz própria. Permissão: termux em "Permitir" e o Modo de
   * código confiável ligado pelo usuário; roda por proot, sem root de verdade. [Ubuntu 26.04 e Alpine 3.25 testados no emulador x86_64]
   */
  (id: string, o?: { name?: string; url?: string; sha256?: string; signal?: AbortSignal; onprogress?: (p: { phase: string; bytes: number; total: number }) => void }): Promise<LinuxDistro>;
  /** Instaladas neste app (sem permissão). */
  list(): Promise<{ name: string; id: string; label: string; manager: string | null; arch: string; installedAt: number }[]>;
  /** O que dá para instalar neste processador. */
  available(): Promise<{ id: string; label: string; bytes: number; source: string }[]>;
}

interface QuilLinux {
  /** (4.12.0) Ubuntu, Debian, Fedora, Alpine, Arch... com o apt/dnf/apk/pacman de verdade e programas glibc comuns. */
  distro: QuilDistro;
  /** Qual Linux este app usa: 'termux-internal' (Linux nativo) se declarar apenas termux e o usuário tiver ligado o Modo
   *  de código confiável; senão 'quil' (máquina virtual). */
  engine(): Promise<'quil' | 'termux-internal'>;
  /** Descrição e estado (sem permissão). [testado] */
  status(): Promise<LinuxInfo>;
  /** Liga a máquina (~25 s). Permissão: linux. exec/run ligam sozinhos. Erros: permission_denied, linux_busy, linux_error, timeout. [testado] */
  start(o?: { memoryMb?: number; network?: boolean; persist?: boolean }): Promise<LinuxBoot>;
  /** Desliga direito (grava e desmonta). [testado] */
  stop(): Promise<{ stopped: boolean; clean?: boolean }>;
  /** Apaga o disco do sistema; {data:true} apaga também /root. Permissão: linux. [implementado] */
  reset(o?: { data?: boolean }): Promise<{ removed: string[] }>;
  /** Processo com saída em fluxo; {pty:true} para terminal. Linux interno e (4.5.0) Termux interno. [testado] */
  spawn(command: string, args?: string[], o?: RunOptions & { pty?: boolean; cols?: number; rows?: number; keepStdin?: boolean }): Promise<LinuxProcess>;
  /** Pedido HTTP a um servidor rodando dentro do Linux (resposta até 3 MB). Só Linux interno. [testado] */
  http(port: number, o?: { method?: string; path?: string; headers?: Record<string, string>; body?: Bytes; timeout?: number }): Promise<{ status: number; ok: boolean; headers: Record<string, string>; body: Uint8Array; text(): Promise<string>; json(): Promise<any> }>;
  /** Memória, disco, processos e tarefas. Só Linux interno. [testado] */
  stats(): Promise<LinuxStats>;
  /**
   * Abre uma porta no aparelho (permissão network.server) ligada ao servidor 127.0.0.1:vmPort de dentro do Linux:
   * navegador do aparelho e, com lanOnly (padrão), outros aparelhos da mesma rede. port 0 = o Quil escolhe (senão
   * 1024-65535). Um processo por conexão: serve para poucos acessos, não para carga. Só Linux interno. [testado]
   */
  expose(vmPort: number, o?: { port?: number; lanOnly?: boolean }): Promise<LinuxExposure>;
  /** on('state', estado), on('network', {host, port, error}), on('fail', mensagem). */
  on(event: 'state' | 'network' | 'fail', fn: (v: any) => void): QuilLinux;
  off(event: string, fn: (v: any) => void): QuilLinux;
  /** Console da máquina (mensagens de inicialização e shell na porta serial). */
  console: QuilLinuxConsole;
  /** Script bash; o.args viram $1, $2... Permissão: linux (ou termux). [testado] */
  exec(script: string, o?: RunOptions): Promise<ExecResult>;
  run(command: string, args?: string[], o?: RunOptions): Promise<ExecResult>;
  which(names: string | string[]): Promise<Record<string, string | null>>;
  /** ~/quil/<id>/<sub> (criada). */
  workspace(sub?: string): Promise<string>;
  writeFile(path: string, data: Bytes): Promise<{ bytes: number }>;
  /** Limite padrão 8 MB. */
  readFile(path: string, o?: { maxBytes?: number }): Promise<Uint8Array>;
  services: QuilLinuxServices;
}

// ---------------------------------------------------------------- linguagens (4.8.0, V5 §07)

type LanguageId = 'lua' | 'perl' | 'ruby' | 'php' | 'r' | 'python' | 'node' | 'typescript' | 'bash' | 'c' | 'cpp' | 'go' | 'rust' | 'java' | 'kotlin';

interface LanguageInfo {
  id: LanguageId; name: string; kind: 'script' | 'compiled'; ext: string;
  /** 'termux-internal' = Linux nativo; 'quil' = máquina virtual (Alpine). */
  engine: 'termux-internal' | 'quil';
  /** Há receita (pacote + programa) para este motor? */
  supported: boolean; installed: boolean;
  /** Programa achado (ex.: 'lua5.4') e seu caminho; null se não instalada. */
  command: string | null; path: string | null; version: string | null;
  /** Pacotes que `ensure`/`run` instalam. */
  packages: string[];
  /** true só onde a suíte do projeto rodou a linguagem de verdade neste motor (veja linguagens.md); false = receita sem prova. */
  verified: boolean;
}

interface LanguageLimits {
  /** Memória: limite de endereços do Linux (lua, perl, ruby, php, python, C, C++, Rust) ou opção da própria máquina (Node, Go, Java). */
  memoryMb?: number;
  /** Tempo de CPU em segundos (o programa é encerrado pelo Linux; diferente de timeout, que é tempo de relógio). */
  cpuSeconds?: number;
  /** Maior arquivo que o programa pode gravar, em MB. */
  fileMb?: number;
}

interface LanguageRunOptions {
  /** Argumentos do programa (até 200), entregues sem passar por interpretação do shell. */
  args?: string[];
  /** Entrada padrão inteira; a execução é não interativa (EOF depois dela, ou na hora se não houver). */
  stdin?: string | Uint8Array;
  /** Outros arquivos da pasta da execução (nomes simples, sem pastas): { 'lib.lua': '...' }. */
  files?: Record<string, string | Uint8Array>;
  /** Nome do arquivo principal (padrão main.<extensão>). */
  main?: string;
  env?: Record<string, string>;
  /** Tempo de relógio em ms (padrão 60000, máximo 30 min). Estourou: o grupo de processos inteiro é encerrado, timedOut = true. */
  timeout?: number;
  /** Cancelamento: o grupo de processos inteiro é encerrado, cancelled = true. */
  signal?: AbortSignal;
  limits?: LanguageLimits;
  /** Trechos de texto à medida que chegam (a execução não espera o fim). */
  onStdout?: (text: string) => void;
  onStderr?: (text: string) => void;
  /** Sem rede nesta execução, mesmo que o app tenha network.internet (imposto pelo sistema operacional). */
  offline?: boolean;
  /** Pede rede só para esta execução (o Quil pergunta se o app não tem a permissão). */
  network?: boolean;
  /** false: não instala a linguagem se faltar (erro language_missing). Padrão true (pede a confirmação do Quil). */
  install?: boolean;
  /** Mantém a pasta da execução (~/quil/<id>/run/<token>) em vez de apagá-la. */
  keep?: boolean;
}

interface LanguageRunResult {
  /** exitCode 0, sem estouro de tempo e sem cancelamento. */
  ok: boolean;
  exitCode: number | null; signal: number | string | null;
  stdout: string; stderr: string;
  timedOut: boolean; cancelled: boolean;
  /** Alguma saída passou de 16 MB e foi cortada. */
  truncated: boolean; durationMs: number;
  language: LanguageId; engine: 'termux-internal' | 'quil'; command: string; version: string | null;
}

interface LanguageProcess extends Emitter {
  language: LanguageId; engine: 'termux-internal' | 'quil'; command: string; version: string | null;
  /** Pasta da execução. */
  dir: string;
  /** on('stdout'|'stderr', Uint8Array), on('exit', info) */
  write(data: Bytes): Promise<any>;
  end(): Promise<any>;
  kill(signal?: string | number): Promise<any>;
  done: Promise<{ exitCode: number; timedOut: boolean; durationMs: number; signal?: number | string | null }>;
}

interface QuilLanguages {
  /** Linguagens do Quil neste motor (Linux nativo ou máquina virtual), com o que está instalado. {detect: false} só lista as receitas. */
  list(o?: { detect?: boolean; versions?: boolean }): Promise<LanguageInfo[]>;
  /** Garante a linguagem instalada (instala pelo Quil.packages, com a confirmação dele). Erros: language_missing (install: false), install_failed, unsupported. No Linux nativo recém-criado o programa novo pode pedir uma biblioteca mais nova que a do bootstrap (CANNOT LINK EXECUTABLE): o Quil atualiza os pacotes uma vez (`updated: true`; `update: false` desliga). */
  ensure(id: LanguageId, o?: { install?: boolean; timeout?: number; update?: boolean }): Promise<{ language: LanguageId; engine: 'termux-internal' | 'quil'; command: string; path: string; version: string | null; installed: boolean; updated: boolean; packages: string[] }>;
  /**
   * Roda o código numa pasta própria (apagada no fim). Erro de sintaxe e de compilação NÃO viram exceção: saem como nas
   * outras execuções (stderr + exitCode diferente de zero). Rejeita só com bad_args, cancelled (antes de começar), unsupported,
   * language_missing, install_failed.
   */
  run(id: LanguageId, source: string | Uint8Array, o?: LanguageRunOptions & { installTimeout?: number }): Promise<LanguageRunResult>;
  /** O mesmo, devolvendo o processo vivo (streaming, write/end/kill). A pasta é apagada quando o processo termina. */
  spawn(id: LanguageId, source: string | Uint8Array, o?: LanguageRunOptions & { eof?: boolean }): Promise<LanguageProcess>;
}

type Pm = { manager?: 'apk' | 'pkg' | 'pip' | 'npm'; timeout?: number; ignoreScripts?: boolean; onStdout?: (b: Uint8Array) => void; signal?: AbortSignal };

interface PackageSignatures {
  /** false se algum pacote npm tem assinatura inválida ou o repositório do sistema foi configurado sem verificar assinatura. */
  ok: boolean;
  pip: { status: 'unavailable'; detail: string };
  npm: { status: 'verified' | 'partial' | 'unsigned' | 'invalid' | 'unavailable' | 'absent'; audited?: number; verified?: number; invalid?: number; missing?: number; attested?: number; detail?: string };
  /** Linux nativo. */
  pkg?: { status: 'signed-index' | 'insecure' | 'unknown' | 'absent'; signedIndexes?: number; keys?: number; insecureOptions?: number; detail: string };
  /** Máquina virtual (Alpine). */
  apk?: { status: 'signed-index' | 'insecure' | 'unknown' | 'absent'; keys?: number; insecureOptions?: number; detail: string };
}

interface QuilPackages {
  /** Linux interno: apk (padrão; "pkg" é traduzido), pip (venv do app) ou npm; rede necessária. Termux: pkg/pip/npm com confirmação.
   *  Linux interno: apk testado; pip/npm pela internet não testados ali. Termux interno (4.5.1): pkg, pip e npm reais testados.
   *  No Termux interno, depois de pkg install/update o Quil apaga os .deb baixados (campo cacheFreed, bytes). */
  install(packages: string | string[], o?: Pm): Promise<ExecResult>;
  remove(packages: string | string[], o?: Pm): Promise<ExecResult>;
  update(packages?: string | string[], o?: Pm): Promise<ExecResult>;
  search(query: string | string[], o?: Pm): Promise<ExecResult>;
  list(o?: Pm): Promise<ExecResult>;
  /**
   * (4.8.0) Trava as dependências do app em um lock "quil-lock/2": pip (roda + sha256), npm (package.json + package-lock.json
   * com integrity sha512) e os pacotes do sistema que o APP instalou (pkg no Linux nativo, apk no Linux interno; os que vieram
   * de fábrica ficam de fora). Tem o motor (arquitetura, ABI do Python, Node) e um digest sha256 do conteúdo. As rodas pip são
   * guardadas no depósito do app (precisa de rede na primeira vez se o cache do pip não tiver a roda). {legacy: true} devolve o
   * formato antigo quil-apk-lock/1 (só Linux interno, sem hashes). [testado no Linux nativo; o Linux interno só nos testes de unidade]
   */
  lock(o?: PackageScope & { offline?: boolean }): Promise<PackageLock>;
  lock(o: { legacy: true }): Promise<{ format: 'quil-apk-lock/1'; packages: { name: string; version: string }[] }>;
  /**
   * (4.8.0) Volta ao que o lock diz. Antes de mexer em qualquer coisa confere: formato, digest (lock_tampered), motor (engine_mismatch),
   * ABI e arquitetura (abi_mismatch), rodas sem hash (build_blocked) e a política de licenças (license_denied). pip e npm são
   * recriados de um ambiente novo: se algo falhar (hash_mismatch, artifact_missing, restore_failed) o ambiente de antes volta como estava
   * (e.rolledBack). {offline: true} nunca vai à internet (no Linux nativo o Android bloqueia a rede do processo): só vale o que o app já
   * guardou. Scripts de instalação do npm NÃO rodam (allowScripts: true libera). Pacotes do sistema exigem o repositório (o Termux e o
   * Alpine só guardam a versão mais recente: version_unavailable se a exata sumiu) e não voltam offline. No Linux nativo mostra uma
   * confirmação ao usuário. Aceita também o lock antigo quil-apk-lock/1. {dryRun: true} só devolve o plano. [testado no Linux nativo]
   */
  restore(lock: PackageLock | { format: 'quil-apk-lock/1'; packages: { name: string; version: string }[] }, o?: PackageRestoreOptions): Promise<PackageRestoreResult>;
  /** (4.8.0) Confere o que está instalado contra um lock (versões, hashes, ABI, depósito de rodas) sem alterar nada. */
  verify(lock: PackageLock, o?: { artifacts?: boolean }): Promise<{ ok: boolean; problems: PackageProblem[]; checked: number }>;
  /**
   * (4.8.0) Assinaturas onde o ecossistema oferece: npm (`npm audit signatures`: assinaturas do registro dos pacotes instalados;
   * precisa de internet), apt/apk (o índice do repositório é assinado e as chaves estão instaladas; o instalador só aceita o que
   * bate com o índice). O PyPI não assina rodas: ali vale o sha256 fixado no lock. Não altera nada. [npm e apt testados no Linux nativo]
   */
  signatures(): Promise<PackageSignatures>;
  /** (4.8.0) Tudo o que está instalado para este app: pip, npm e pacotes do sistema, com versão, licença, origem e camada. */
  inventory(o?: PackageScope): Promise<PackageInventory>;
  /** (4.8.0) Dependências quebradas ou incompatíveis (pip check, npm ls, dpkg --audit + apt-get check). */
  conflicts(): Promise<{ ok: boolean; conflicts: { manager: 'pip' | 'npm' | 'pkg' | 'apk'; kind: string; package?: string; version?: string; requirement?: string; installed?: string; detail: string }[] }>;
  /** (4.8.0) Licenças do que está instalado, agrupadas, com a classe (permissiva, copyleft fraco/forte/de rede, desconhecida). */
  licenses(o?: PackageScope & { policy?: PackageLicensePolicy }): Promise<{ total: number; summary: PackageLicenseGroup[]; copyleft: PackageLicenseGroup[]; unknown: PackageLicenseGroup[]; violations?: PackageProblem[] }>;
  /** (4.8.0) Depósito de rodas e caches DESTE app (nada é compartilhado entre apps). */
  cache: {
    usage(): Promise<{ storeBytes: number; pipCacheBytes: number; npmCacheBytes: number; systemCacheBytes: number; environmentBytes: number; quotaBytes: number; totalBytes: number; shared: false }>;
    /** Limpa o que for true. keep: um lock; no depósito só ficam as rodas que ele pede. */
    clean(o: { store?: boolean; pip?: boolean; npm?: boolean; system?: boolean; keep?: PackageLock }): Promise<{ ok: boolean; freedBytes: number; cleaned: string[] }>;
  };
}

/** (4.8.0) Gerenciadores: pip e npm (ambientes só do app), pkg (Linux nativo, Termux) e apk (Linux interno, Alpine). */
type PackageManagerName = 'pip' | 'npm' | 'pkg' | 'apk';
type PackageScope = { managers?: PackageManagerName[] };
type PackageLicenseClass = 'public-domain' | 'permissive' | 'weak-copyleft' | 'strong-copyleft' | 'network-copyleft' | 'unknown';
type PackageLicensePolicy = { deny?: (PackageLicenseClass | string)[]; allowUnknown?: boolean };
type PackageLicenseGroup = { license: string; class: PackageLicenseClass; count: number; packages: string[] };
type PackageProblem = { code: string; manager?: PackageManagerName; name?: string; expected?: string; actual?: string; detail?: string };
type PackageEngine = { kind: 'termux-internal' | 'quil'; os: string; libc: string; arch: string; machine: string; python: string; pythonAbi: string; pythonPlatform: string; node: string; nodePlatform: string; nodeArch: string };
type PackageEntry = {
  manager: PackageManagerName; name: string; version: string;
  /** Pedido pelo app (true) ou trazido como dependência (false). */ direct?: boolean;
  license?: string; licenseClass?: PackageLicenseClass;
  /** De onde veio a licença: o próprio pacote (metadados), 'symlink' (SPDX ligado pelo repositório de pacotes do Linux nativo), 'texto' (reconhecida por frases: aproximada) ou 'herdada:<pacote>'. */ licenseSource?: string;
  origin?: string | null; arch?: string; path?: string;
  /** pip: a roda no depósito do app e suas etiquetas. */ artifact?: { file: string; sha256: string; tags?: string[]; pure?: boolean } | null;
  /** npm: sha512 do tarball no package-lock. */ integrity?: string | null; installScript?: boolean; os?: string[] | null; cpu?: string[] | null;
  sha256?: string | null; size?: number;
  /** Só no inventário do sistema: 'bootstrap' (veio de fábrica na mesma versão), 'app' (instalado ou atualizado depois), 'base' (imagem do Linux interno) ou 'desconhecida'. */ layer?: string;
};
type PackageInventory = { format: 'quil-inventory/1'; createdAt: string; app: string; engine: PackageEngine; entries: PackageEntry[]; totals: Record<'all' | PackageManagerName, number>; notes: { manager: string; note: string }[] };
type PackageLock = {
  format: 'quil-lock/2'; createdAt: string; app: string; engine: PackageEngine; entries: PackageEntry[];
  /** Os dois arquivos do npm, como estão. */ npm?: { packageJson: object; packageLock: object };
  /** sha256 do conteúdo (formato, motor, entradas e arquivos do npm): quem edita o lock à mão leva lock_tampered. */ digest: string;
  warnings?: { code: string; manager?: string; name?: string; version?: string; detail?: string }[];
};
type PackageRestoreOptions = PackageScope & { offline?: boolean; allowScripts?: boolean; dryRun?: boolean; policy?: PackageLicensePolicy };
type PackageRestoreResult = {
  ok: boolean; dryRun: boolean; applied: Partial<Record<PackageManagerName, number>>;
  plan: { offline: boolean; allowScripts: boolean; counts: Record<PackageManagerName, number>; entries: { manager: string; name: string; version: string }[]; scripts: string[]; scriptsSkipped: string[] };
  warnings: { code: string; detail: string }[]; problems?: PackageProblem[];
};

/**
 * (4.3.0) Motor do Python:
 *  - 'native': CPython 3.14.10 no processador do aparelho, num processo ISOLADO (sem permissão; só 64 bits:
 *    arm64-v8a e x86_64). Sem disco gravável e sem rede próprios: arquivos da pasta privada do app e HTTP pelo módulo
 *    `quil` dentro do Python (import quil; quil.read_text, quil.write_text, quil.listdir, quil.fetch...), com as
 *    permissões de rede do app. Sem pip (só a biblioteca padrão). Ver runtimes/python-native.md.
 *  - 'linux': Python do Linux interno (permissão linux) ou do Termux; tem pip e arquivos do Linux.
 *  - 'auto': o nativo se existir no aparelho, senão o linux.
 * Sem engine: apps que declaram "linux" ou "termux" usam o linux (como antes); os outros, o nativo.
 */
type PythonEngine = 'native' | 'linux' | 'auto';
interface PythonRunOptions extends RunOptions { engine?: PythonEngine; binary?: boolean }
interface QuilPython {
  /** Devolve ExecResult com engine ('native' | 'linux'). Nativo: código até 1 milhão de caracteres, até 10 min, saída até 8 MB. [testado] */
  run(code: string, o?: PythonRunOptions): Promise<ExecResult>;
  /** native: arquivo da pasta privada do app (Quil.fs); linux: caminho dentro do Linux. */
  runFile(path: string, o?: PythonRunOptions): Promise<ExecResult>;
  /** INPUT = dados enviados; devolve o JSON da última linha impressa. */
  call(code: string, input?: any, o?: PythonRunOptions): Promise<any>;
  /** (4.3.0) Só nativo. Saída em fluxo, entrada interativa e kill(). Até 6 h; 2 programas por app. [testado] */
  spawn(code: string, o?: PythonRunOptions & { eof?: boolean }): Promise<ShellProcess>;
  /** (4.3.0) Motor nativo neste aparelho. [testado] */
  engines(): Promise<{ available: boolean; version: string | null; abi: string; translated: boolean; defaultEngine: 'native' | 'linux'; reason: string | null }>;
  /** Só linux (engine 'native' ou 'auto': erro unsupported). */
  install(packages: string | string[], o?: Pm & { engine?: PythonEngine }): Promise<ExecResult>;
  uninstall(packages: string | string[], o?: { engine?: PythonEngine }): Promise<ExecResult>;
  list(o?: { engine?: PythonEngine }): Promise<{ name: string; version: string }[]>;
  version(o?: { engine?: PythonEngine }): Promise<string>;
}

/**
 * (4.4.0) Motor do Node.js:
 *  - 'native': Node.js 26.15.1 (4.13.0; antes, 24.22.3) no processador do aparelho, num processo ISOLADO (sem permissão; só 64 bits:
 *    arm64-v8a e x86_64). Sem disco gravável e sem rede próprios: `require('quil')` (ou `globalThis.quil` em ES
 *    module) para a pasta privada do app (readText, writeText, appendText, readBytes, writeBytes, list, stat, exists,
 *    mkdir, remove) e o `fetch` global passa pela rede do Quil, com as permissões do app. Sockets diretos (net, http
 *    servidor) não funcionam. Sem npm (só os módulos internos do Node). Ver runtimes/node-native.md.
 *  - 'linux': Node da máquina virtual (permissão linux; Quil.packages.install(['nodejs'])) ou do Linux nativo; tem npm.
 *  - 'auto': o nativo se existir no aparelho, senão o linux.
 * Sem engine: apps que declaram "linux" ou "termux" usam o linux (como antes); os outros, o nativo.
 */
type NodeEngine = 'native' | 'linux' | 'auto';
interface NodeRunOptions extends RunOptions { engine?: NodeEngine; module?: boolean; binary?: boolean }
interface QuilNode {
  /** CommonJS; {module:true} = ES module (await no topo, import de 'node:*'). Devolve ExecResult com engine. [testado] */
  run(code: string, o?: NodeRunOptions): Promise<ExecResult>;
  /** native: arquivo da pasta privada do app (.ts vira TypeScript, .mjs ES module); linux: caminho no Linux. */
  runFile(path: string, o?: NodeRunOptions): Promise<ExecResult>;
  /** Remoção de tipos do Node (sem enum/namespace: são TypeScript que gera código). [testado] */
  runTypeScript(code: string, o?: NodeRunOptions): Promise<ExecResult>;
  /** (4.4.0) INPUT = dados enviados; devolve o JSON da última linha impressa. [testado] */
  call(code: string, input?: any, o?: NodeRunOptions): Promise<any>;
  /** (4.4.0) Só nativo. Saída em fluxo, entrada interativa e kill(). Até 6 h; 2 programas por app. [testado] */
  spawn(code: string, o?: NodeRunOptions & { eof?: boolean; typescript?: boolean }): Promise<ShellProcess>;
  /** (4.4.0) Motor nativo neste aparelho. [testado] */
  engines(): Promise<{ available: boolean; version: string | null; abi: string; translated: boolean; defaultEngine: 'native' | 'linux'; reason: string | null }>;
  /** Só linux (engine 'native' ou 'auto': erro unsupported). */
  install(packages: string | string[], o?: Pm & { engine?: NodeEngine }): Promise<ExecResult>;
  uninstall(packages: string | string[], o?: { engine?: NodeEngine }): Promise<ExecResult>;
  list(o?: { engine?: NodeEngine }): Promise<any>;
  /** 'v26.15.1' no nativo da 4.13.0. */
  version(o?: { engine?: NodeEngine }): Promise<string>;
}

type CompileOptions = { flags?: string[]; run?: boolean; args?: string[]; stdin?: string; timeout?: number; runTimeout?: number };
type CompileResult = { ok: boolean; source: string; output: string | null; log: string; run?: ExecResult };

interface QuilCompiler {
  /** gcc ou clang. Antes: Quil.packages.install(['build-base']). C e C++ testados no Linux interno; em 32 bits long tem 4 bytes. */
  c(code: string, o?: CompileOptions): Promise<CompileResult>;
  cpp(code: string, o?: CompileOptions): Promise<CompileResult>;
  /** pkg install rust */
  rust(code: string, o?: CompileOptions): Promise<CompileResult>;
  /** pkg install golang */
  go(code: string, o?: CompileOptions): Promise<CompileResult>;
  /** npm i -g typescript */
  typescript(code: string, o?: CompileOptions): Promise<CompileResult>;
  /** C -> .wasm sem libc (clang + lld). Instancie com WebAssembly.instantiate(await Quil.compiler.readOutput(r.output)). */
  wasm(code: string, o?: CompileOptions): Promise<CompileResult>;
  readOutput(path: string): Promise<Uint8Array>;
}

interface QuilGit {
  /** git (já vem na máquina virtual, testado; no Linux nativo: pkg install git). cwd = o.dir. */
  run(args: string[], o?: { dir?: string; cwd?: string; stdin?: string; timeout?: number }): Promise<ExecResult>;
  init(dir: string): Promise<ExecResult>;
  clone(url: string, dir: string, o?: { depth?: number; branch?: string }): Promise<ExecResult>;
  status(dir: string): Promise<{ branch: string; files: { status: string; path: string }[] }>;
  add(dir: string, paths?: string | string[]): Promise<ExecResult>;
  commit(dir: string, message: string, o?: { author?: string }): Promise<ExecResult>;
  log(dir: string, n?: number): Promise<{ hash: string; author: string; date: string; subject: string }[]>;
  diff(dir: string, o?: { staged?: boolean }): Promise<string>;
  branch(dir: string): Promise<{ current: boolean; name: string }[]>;
  checkout(dir: string, ref: string, o?: { create?: boolean }): Promise<ExecResult>;
  merge(dir: string, ref: string): Promise<ExecResult>;
  pull(dir: string): Promise<ExecResult>;
  push(dir: string, o?: { remote?: string; branch?: string }): Promise<ExecResult>;
  /**
   * Guarda o token cifrado no cofre do app (Android Keystore); os comandos de Quil.git o usam para https://<host>,
   * entregue ao git só na memória de cada comando. Nada em texto puro (apaga o do mesmo host gravado antes).
   * Comandos git chamados por Quil.linux.exec não recebem o token. Permissão: linux (ou termux).
   */
  setCredentials(o: { host: string; username: string; token: string }): Promise<ExecResult>;
  /** (4.2.0) Esquece o token guardado para o host. */
  removeCredentials(host: string): Promise<ExecResult>;
}

/**
 * (4.4.0) engine 'native' (padrão para quem não declara linux/termux): cliente SSH no próprio Quil (JSch), sem Termux
 * e sem Linux. Rede pela conferência de destino do Quil (network.internet / network.local / network.loopback).
 * identity = NOME de uma chave criada por keygen (a privada fica no cofre do app e nunca volta ao JavaScript);
 * ou password; ou privateKey (PEM, desaconselhado). Chave do servidor: guardada no primeiro uso e conferida depois
 * (erro host_key_changed); hostKey: 'SHA256:...' fixa a esperada; strict: true recusa servidor desconhecido.
 * Servidores só com chave ed25519 funcionam (verificação Ed25519 própria do Quil). engine 'linux': openssh do Linux
 * interno ou do Termux, como antes (identity = caminho do arquivo).
 */
interface SshTarget {
  host: string; user?: string; port?: number; identity?: string; password?: string; privateKey?: string; passphrase?: string;
  hostKey?: string; strict?: boolean; connectTimeout?: number; engine?: 'native' | 'linux';
}
interface SftpEntry { name: string; isDir: boolean; size: number; mtime: number; permissions: string }

interface QuilSsh {
  /** Nativo: ExecResult + hostKey (impressão digital do servidor). [testado contra OpenSSH] */
  exec(target: SshTarget, command: string, o?: { stdin?: string; timeout?: number }): Promise<ExecResult & { hostKey?: string }>;
  /** Nativo: par ECDSA P-256 (ou RSA 3072) no cofre -> publicKey para o authorized_keys do servidor. Linux: ed25519 em arquivo. [testado] */
  keygen(name?: string, o?: { type?: 'ecdsa' | 'rsa'; replace?: boolean; engine?: 'native' | 'linux' }): Promise<{ identity: string; publicKey: string; fingerprint?: string }>;
  /** (4.4.0) Nomes das chaves nativas. */
  keys(): Promise<string[]>;
  deleteKey(name: string): Promise<boolean>;
  /** (4.4.0) Esquece a chave guardada de um servidor (reinstalado). */
  forgetHost(host: string, port?: number): Promise<number>;
  /** Nativo: SFTP; localPath = pasta privada do app (Quil.fs). [testado] */
  upload(target: SshTarget, localPath: string, remotePath: string): Promise<any>;
  download(target: SshTarget, remotePath: string, localPath: string): Promise<any>;
  /** (4.4.0) SFTP nativo. */
  list(target: SshTarget, remotePath?: string): Promise<SftpEntry[]>;
  stat(target: SshTarget, remotePath: string): Promise<{ exists: boolean; isDir?: boolean; size?: number; mtime?: number }>;
  remove(target: SshTarget, remotePath: string): Promise<any>;
  mkdir(target: SshTarget, remotePath: string): Promise<any>;
  rename(target: SshTarget, from: string, to: string): Promise<any>;
  /** Comandos sftp em texto: só engine 'linux'. */
  sftp(target: SshTarget, commands: string | string[]): Promise<ExecResult>;
  /** 127.0.0.1:localPort -> remoteHost:remotePort do lado do servidor (network.server). Nativo: {sid, localPort, close()}. */
  forward(target: SshTarget, localPort: number, remoteHost: string, remotePort: number): Promise<any>;
  stopForward(localPort: number): Promise<any>;
  /**
   * Servidor SSH. Linux interno: exige authorizedKeys (chaves públicas; senha não é aceita), instala openssh-server na
   * primeira vez (internet) e abre a porta no aparelho (linux + network.server). Usuário: root (da máquina, não do
   * aparelho). Confira `fingerprint` no cliente. [testado]
   */
  serverStart(o?: { authorizedKeys: string | string[]; port?: number; lanOnly?: boolean }): Promise<ExecResult & { port?: number; urls?: string[]; user?: 'root'; fingerprint?: string; close?(): Promise<any> }>;
  serverStop(): Promise<any>;
}

interface QuilFfmpeg {
  /** Antes: Quil.packages.install(['ffmpeg']). Arquivos precisam estar no Linux (Quil.linux.writeFile). Sem aceleração por hardware. [testado] */
  run(args: string[], o?: RunOptions): Promise<ExecResult>;
  probe(path: string): Promise<any>;
}

interface Terminal extends Emitter {
  /** só Termux */
  port?: number;
  /** on('data', Uint8Array), on('title'), on('exit') */
  write(data: Bytes): Promise<any>;
  resize(cols: number, rows: number): Promise<any>;
  close(): Promise<any>;
}

interface QuilTerminal {
  /** PTY real. Máquina virtual: permissão linux (testado). Linux nativo: PTY direto, só permissão termux, sem porta local
   *  (testado); term.interrupt() manda Ctrl+C. */
  open(o?: { command?: string; cols?: number; rows?: number; cwd?: string; port?: number; env?: Record<string, string>; network?: boolean }): Promise<Terminal>;
}

/**
 * (4.4.0) Link https público SEM o Termux, para uma porta de um servidor DESTE app (Quil.server.start, Quil.tcp.listen,
 * Quil.linux.expose; outra porta: erro not_owner). Permissões network.server + network.internet e confirmação do usuário
 * a cada vez. O serviço do túnel vê o tráfego; o endereço muda a cada conexão.
 *  - 'localhost.run' (padrão), 'pinggy' (60 min), 'serveo': SSH reverso nativo, sem conta.
 *  - 'ssh': seu servidor (host, user, identity|password, sshPort, remotePort; GatewayPorts no servidor).
 *  - 'cloudflare': cloudflared 2026.11.2 dentro do Linux interno (permissão linux), para uma porta DO LINUX; baixa
 *    37,7 MB na primeira vez, com hash conferido.
 *  - 'termux' (versões antigas): vira o provedor padrão (localhost.run); o Quil não usa o app Termux.
 */
type TunnelProvider = 'localhost.run' | 'pinggy' | 'serveo' | 'ssh' | 'cloudflare' | 'termux';
interface QuilTunnel {
  start(port: number, o?: { provider?: TunnelProvider; host?: string; user?: string; sshPort?: number; identity?: string; password?: string; remotePort?: number; hostKey?: string }): Promise<{ url: string; port: number; provider: string; sid?: string; close(): Promise<any> }>;
  stop(port: number): Promise<any>;
  status(port: number): Promise<any>;
  providers(): Promise<{ id: string; host: string; note: string }[]>;
}

type OcrOptions = Scope & { lang?: string; psm?: number; trainedData?: string };

interface QuilOcr {
  /**
   * Texto de uma imagem (3.5.0: Tesseract embutido, offline; 'por', 'eng', 'por+eng'; outro idioma com trainedData).
   * {engine:'termux'} usa o tesseract do Termux (permissão termux). [testado] Erros: ocr_language, bad_media.
   */
  run(path: string, o?: OcrOptions & { engine?: 'native' | 'termux'; timeout?: number }): Promise<string>;
  /** (3.5.0) Com confiança 0-100 e, com words:true, a caixa de cada palavra. [testado] */
  recognize(path: string, o?: OcrOptions & { words?: boolean }): Promise<{ text: string; confidence: number; width: number; height: number; words?: { text: string; confidence: number; x: number; y: number; width: number; height: number }[] }>;
  /** (3.5.0) Idiomas incluídos. */
  languages(): Promise<string[]>;
}

// ====================================================================== processamento isolado, modelos e runtimes (3.5.0)

type WasmData = Bytes | { path: string; scope?: 'private' | 'all' };

interface QuilWasm {
  /** O WebView do aparelho oferece o motor isolado? */
  status(): Promise<{ supported: boolean }>;
  /**
   * Módulo WebAssembly num processo ISOLADO (sem DOM, rede ou arquivos), com WASI. Sem fn, executa _start.
   * Módulos acima de ~3 MB: passe {path}. [testado] Erros: timeout, memory_limit, script_error, too_large, unsupported.
   */
  run(module: WasmData, o?: { args?: string[]; env?: Record<string, string>; stdin?: WasmData; files?: Record<string, WasmData>; fn?: string; fnArgs?: (number | string)[]; timeout?: number; memoryMb?: number }): Promise<{ exitCode: number; result: any; stdout: string; stderr: string; files: Record<string, Uint8Array>; memoryBytes: number; ms: number }>;
  /** Corpo de função JavaScript (usa `input`, devolve com `return`) no mesmo processo isolado, sem a API Quil. [testado] */
  script(code: string, input?: any, o?: { timeout?: number; memoryMb?: number }): Promise<{ result: any; stdout: string; stderr: string; ms: number }>;
}

type TensorType = 'float32' | 'float64' | 'int8' | 'uint8' | 'int16' | 'int32' | 'int64' | 'bool';
interface TensorInput { data?: ArrayBufferView | number[]; path?: string; dims: number[]; type?: TensorType }
interface TensorOutput { dims: number[]; type: TensorType; data?: any; path?: string }

/** (4.9.0) Onde o modelo .onnx roda: ver Quil.models.load. */
type ModelAccelerator = 'cpu' | 'xnnpack' | 'nnapi' | 'auto';
interface ModelAcceleratorInfo {
  requested: ModelAccelerator;
  /** O provedor que de fato carregou o modelo (o 'auto' pode recuar). */
  effective: 'cpu' | 'xnnpack' | 'nnapi';
  /** false só no 'nnapi': esse roda num processo SEM isolamento. */
  isolated: boolean;
  npuOnly: boolean;
  /** Provedores que o 'auto' tentou e não usou, com o motivo. */
  fallbacks: { tried: string; reason: string }[];
}
interface ModelReport {
  /** false no processo isolado (não há onde gravar o perfil por nó): só o 'nnapi' mede. */
  measured: boolean;
  reason?: string;
  /** Por provedor do ONNX Runtime (CPUExecutionProvider, NnapiExecutionProvider, XnnpackExecutionProvider): nós e microssegundos. */
  executionProviders?: Record<string, { nodes: number; micros: number }>;
  nodesTotal?: number;
  nodesOutsideCpuProvider?: number;
  /** O que o perfil prova e o que NÃO prova (sem npuOnly, o NNAPI pode ter usado só a referência em CPU). */
  verdict?: string;
  accelerator: { accelerator: ModelAccelerator; npuOnly: boolean; fp16: boolean; nchw: boolean };
  isolated: boolean;
}

interface QuilModel {
  sid: string;
  inputs: { name: string; type: string; shape: number[] }[];
  outputs: { name: string; type: string; shape: number[] }[];
  accelerator: ModelAcceleratorInfo;
  /**
   * Saídas por nome, TODAS as do modelo (inclusive uma chamada `_meta`). Os tempos (ms total com a ponte, runMs só a inferência no ONNX
   * Runtime) saem por `Quil.models.timing(saida)`, que nunca colide com uma saída; `saida._meta` (não enumerável) só traz os tempos
   * quando o modelo não tem uma saída com esse nome. (4.10.0: timing; antes, uma saída `_meta` era sobrescrita pelos tempos.)
   */
  run(feeds: Record<string, TensorInput>, o?: { outputDir?: string; timeout?: number }): Promise<Record<string, TensorOutput> & { readonly _meta?: TensorOutput | { ms: number; runMs: number } }>;
  /** Em que provedor cada nó rodou. Rode o modelo ao menos uma vez antes; o perfil se encerra na primeira chamada. [testado no emulador: só a referência em CPU] */
  report(o?: { timeout?: number }): Promise<ModelReport>;
  close(): Promise<any>;
}

interface QuilModels {
  /** Arquivos .onnx na pasta privada. */
  list(): Promise<{ path: string; size: number }[]>;
  /** Tempos {ms, runMs} do objeto devolvido por `model.run()`, ou null se ele não veio de run(). Não colide com nenhuma saída do modelo. (4.10.0) */
  timing(outputs: object): { ms: number; runMs: number } | null;
  /**
   * ONNX Runtime num processo isolado, até 2 modelos por app, 512 MB cada. Não há tokenizador: o app prepara os tensores.
   * (4.9.0: accelerator, npuOnly, fp16, nchw, report() e _meta; declare "minQuil": "4.9.0") accelerator: 'cpu' (padrão) e 'xnnpack' (CPU otimizada) rodam ISOLADOS. 'nnapi' (NPU/DSP/GPU pelo Android) roda num processo
   * SEM isolamento e exige a permissão `accelerator` (alto risco); npuOnly exclui a CPU de referência do NNAPI. 'auto' nunca
   * pergunta: usa o NNAPI só com a permissão já em Permitir e um dispositivo NPU/GPU provado por Quil.compute.accelerators(),
   * senão XNNPACK, senão CPU; o resultado traz accelerator.effective e os recuos.
   * [testado] Erros: model_error, too_large, busy, permission_denied (nnapi sem a permissão), bad_args.
   */
  load(path: string, o?: Scope & { timeout?: number; accelerator?: ModelAccelerator; npuOnly?: boolean; fp16?: boolean; nchw?: boolean }): Promise<QuilModel>;
  /**
   * (4.13.0) Mede o modelo em cada caminho deste aparelho (CPU de referência, XNNPACK e, com a permissão accelerator, NPU/DSP/GPU pelo NNAPI) e guarda a
   * escolha: depois disso, load com accelerator 'auto' usa o que ganhou (fora do isolamento só com 10% de ganho ou mais). withinTolerance compara as saídas
   * com a CPU. inputs como em run(); sem eles, o Quil inventa entradas do formato declarado. npu: true pede a permissão. [testado no emulador, sem NPU]
   */
  qualify(path: string, o?: Scope & { inputs?: Record<string, any>; dims?: Record<string, number>; runs?: number; tolerance?: number; threads?: number; npu?: boolean }): Promise<{ best: string; why: string;
    paths: { path: string; states: { requested: boolean; available: boolean; loaded: boolean; executed: boolean; fallback: boolean | string }; medianMs?: number; p95Ms?: number; firstRunMs?: number; loadMs?: number;
      memory?: any; error?: string; withinTolerance?: boolean; operators?: any[]; thermal?: any }[] }>;
}

interface QuilRuntimes {
  /** Runtimes que vêm no Quil. Só carregam se estiverem em "runtimes" no manifesto. [testado] */
  list(): Promise<{ name: 'pyodide' | 'typescript' | 'ruffle' | 'react' | 'abridor' | 'windows' | 'dos'; version: string; license: string; declared: boolean; url: string; entry: string }[]>;
}

interface QuilPyodide {
  /** Python embutido (Pyodide, offline, sem Termux; só a biblioteca padrão). Manifesto: "runtimes": ["pyodide"]. [testado] */
  load(o?: object): Promise<any>;
  /** Código com INPUT (o valor passado) -> valor da última expressão. Erro: script_error, runtime_not_declared. */
  run(code: string, input?: any): Promise<any>;
}

interface QuilTs {
  /** Compilador TypeScript embutido. Manifesto: "runtimes": ["typescript"]. [testado] */
  load(): Promise<any>;
  /** Transpila um arquivo (não verifica tipos entre arquivos). */
  transpile(code: string, o?: { compilerOptions?: object; fileName?: string }): Promise<{ js: string; diagnostics: string[] }>;
}

// ====================================================================== hardware, computação e modelos de linguagem (4.0.0)

interface ThermalState { status: 'none' | 'light' | 'moderate' | 'severe' | 'critical' | 'emergency' | 'shutdown' | 'unknown'; statusCode: number;
  headroom10s: number | null; powerSave: boolean; sustainedPerformanceSupported: boolean; batteryPercent: number | null; charging: boolean; batteryTemperatureC: number | null; }
interface DeviceProfile {
  format: 'quil-device-profile/1'; generatedAt: number;
  device: { manufacturer: string; model: string; brand: string; hardware: string };
  soc: { manufacturer: string | null; model: string };
  android: { sdk: number; release: string; securityPatch: string; pageSize: number };
  cpu: { abis: string[]; cores: number; maxFrequencyKHz: number[]; performanceCores: number; recommendedThreads: number; features: string[] };
  memory: { totalBytes: number; availableBytes: number; lowMemory: boolean; appHeapLimitMb: number };
  storage: { freeBytes: number; totalBytes: number };
  vulkan: { declared: boolean; apiVersion: string | null; hardwareLevel: number | null; compute: boolean; note: string };
  codecs: { total: number; hardwareVideo: { name: string; type: string; encoder: boolean }[] };
  npu: { available: null; note: string }; nnapi: { platformApi: boolean; deprecated: boolean };
  thermal: ThermalState;
}
interface QuilHardware {
  /** Perfil do aparelho em JSON (só o que o Android público informa). [testado] */
  profile(): Promise<DeviceProfile>;
  /**
   * (4.12.0) A decisão pronta para este aparelho: use em vez de inventar limites. O usuário pode trocar a faixa em Ajustes e em Detalhes; calor e
   * economia de energia baixam as escolhas do momento (pergunte de novo quando watchThermal avisar). [testado]
   */
  tier(): Promise<{ tier: 'basic' | 'medium' | 'high'; source: 'auto' | 'user'; reasons: string[]; measured?: any;
    choices: { quality: 'low' | 'medium' | 'high'; pixelRatio: number; fps: number; shadows: boolean; antialias: boolean; textureMax: number; threads: number; maxModelMb: number; contextSize: number } }>;
  thermal(): Promise<ThermalState>;
  /** fn(estado) quando o nível de aquecimento mudar. [implementado] */
  watchThermal(fn: (t: ThermalState) => void): Promise<{ close(): Promise<any> }>;
}
interface GpuInfo { api: string; renderer: string; vendor: string; version: string; extensions: string[]; maxWorkGroupCount: number[]; maxWorkGroupSize: number[];
  maxInvocations: number; maxStorageBufferBindings: number; maxStorageBlockBytes: number; isolated: boolean; }
interface QuilGpu {
  /** OpenGL ES 3.1 compute num processo isolado. Erro unsupported se não houver. [testado] */
  info(): Promise<GpuInfo>;
  /** Executa um compute shader GLSL ES 3.10. Até 8 buffers e 128 MB. Erros: unsupported, gpu_error, timeout, sandbox_error. [testado] */
  run(o: { shader: string; dispatch: number[]; buffers: { binding: number; data?: ArrayBuffer | ArrayBufferView; size?: number; read?: boolean }[]; timeout?: number }):
    Promise<{ outputs: Record<number, Uint8Array>; computeMs: number; compileMs: number; renderer: string; backend: 'gles-compute' }>;
}
type ComputeBackend = 'cpu' | 'gpu' | 'vulkan' | 'opencl';
interface QuilCompute {
  gpu: QuilGpu;
  /** V5: Vulkan Compute no processo isolado da GPU. [testado no emulador] */
  vulkan: {
    /** Dispositivo, limites, subgrupos, memória e timestamps, ou {available:false, reason}. */
    info(): Promise<any>;
    /** GLSL 450 (compilado no aparelho, com cache) ou SPIR-V. Buffers nos bindings 0..n-1; push até 128 bytes. gpuMs = timestamps da GPU (null se o driver não der). */
    run(o: { glsl?: string; spirv?: ArrayBufferView | ArrayBuffer; dispatch: number[]; buffers: { data?: ArrayBufferView | ArrayBuffer; size?: number; read?: boolean }[]; push?: ArrayBufferView; timeout?: number }):
      Promise<{ outputs: Record<number, Uint8Array>; gpuMs: number | null; submitMs: number; totalMs: number; compileMs: number | null; device: string; backend: 'vulkan' }>;
  };
  /** V5: OpenCL do fabricante (quando o aparelho oferece aos apps; o emulador não tem). Erro unsupported sem driver. [não verificado em aparelho] */
  opencl: {
    info(): Promise<{ available: boolean; reason?: string; platforms?: any[] }>;
    run(o: { source: string; kernel: string; args: ({ buffer: { data?: ArrayBufferView | ArrayBuffer; size?: number; read?: boolean } } | { int: number } | { float: number })[]; global: number[]; local?: number[]; timeout?: number }):
      Promise<{ outputs: Record<number, Uint8Array>; gpuMs: number | null; buildMs: number; totalMs: number; device: string; backend: 'opencl' }>;
  };
  /** Aceleradores do NNAPI (CPU, GPU, NPU/DSP) e se um modelo de teste EXECUTOU em cada um, com resultado conferido. npuExecuted só é true com execução real. [testado no emulador: só a referência em CPU] */
  accelerators(): Promise<{ format: string; devices: { name: string; type: string; status: string; executed: boolean; correct: boolean }[]; npuDeclared: boolean; npuExecuted: boolean; summary: string; vendorSdks: { status: 'not_verified'; present: Record<string, boolean> };
    /** ONNX Runtime embutido: provedores compilados (nomes do ORT) e dispositivos que ele enxerga. */
    ort: { available: boolean; providers?: string[]; epDevices?: { ep: string; vendor: string; type: string; deviceVendor: string }[]; xnnpack?: boolean; nnapi?: boolean; reason?: string };
    /** Qualcomm QNN/Hexagon: usableByQuil é false enquanto o runtime embutido não trouxer o provedor QNN e houver validação em Snapdragon. */
    qnn: { ortProviderCompiled: boolean; vendorLibrariesPresent: boolean; usableByQuil: boolean; reason: string };
    /** O que o Quil recomenda para inferência .onnx neste aparelho, e por quê (por disponibilidade e prova de execução, não por velocidade). */
    recommendation: { modelInference: 'nnapi' | 'xnnpack' | 'cpu'; why: string; note: string } }>;
  /** Escolhe o backend e explica (medição salva deste aparelho, disponibilidade real, tamanho do trabalho). [testado] */
  route(o: { m?: number; k?: number; n?: number; work?: number }): Promise<{ backend: ComputeBackend; reason: string; measured: boolean; extrapolated?: boolean; candidates: { backend: ComputeBackend; available: boolean; why?: string; ms?: number; correct?: boolean }[] }>;
  /** a (m×k) por b (k×n), float32. 'auto' usa o roteador; os outros não trocam sem avisar. [testado] */
  matmul(a: Float32Array, b: Float32Array, m: number, k: number, n: number, o?: { backend?: 'auto' | ComputeBackend }):
    Promise<{ data: Float32Array; backend: ComputeBackend; ms: number; gpuMs?: number | null; computeMs?: number; renderer?: string; fallback?: string; route?: { backend: string; reason: string; measured: boolean } }>;
  /** Mede cada backend com dados reais (com aquecimento), confere com a CPU e guarda a medição para o roteador. [testado] */
  benchmark(o?: { size?: number; save?: boolean }): Promise<{ size: number; at: number; best: ComputeBackend | null; saved?: boolean; results: { backend: ComputeBackend; ms?: number; gpuMs?: number | null; computeMs?: number; correct?: boolean; error?: string; message?: string; renderer?: string }[] }>;
  savedBenchmark(): Promise<any | null>;
}
interface LlmResult { text: string; finishReason: 'stop' | 'length' | 'cancelled' | 'timeout' | 'error'; promptTokens: number; tokens: number; firstTokenMs: number; totalMs: number; tokensPerSecond: number; /** (4.12.0) Só com `json`: o objeto pronto. */ json?: any; }
/** JSON Schema aceito em `json`: object, array, string (enum, pattern simples), number, integer, boolean, null, anyOf. */
type LlmSchema = Record<string, any>;
interface LlmOptions {
  /** (4.12.0) O modelo só consegue escrever o que o esquema permite; r.json traz o objeto. Erro json_incomplete se faltarem tokens. [testado] */ json?: LlmSchema;
  /** (4.12.0) Gramática GBNF própria (Quil.llm.grammar(esquema) devolve a de um JSON Schema). */ grammar?: string;
  /** (4.12.0) Corta opções improváveis (0 a 1). */ minP?: number; /** (4.12.0) Acima de 1 repete menos. */ repeatPenalty?: number;
  /** (4.12.0) false: não aproveita o começo igual ao da pergunta anterior (por padrão aproveita e responde mais rápido). */ reuse?: boolean;
  maxTokens?: number; temperature?: number; topP?: number; topK?: number; seed?: number; timeout?: number; stop?: string | string[]; onToken?: (t: string) => void; signal?: AbortSignal; }
interface LlmModel {
  sid: string;
  info: { description: string; parameters: number; sizeBytes: number; embeddingSize: number; contextSize: number; hasChatTemplate: boolean; cpu: string; threads: number; loadMs: number; backend: 'cpu' | 'vulkan'; gpuLayers?: number; gpu?: { available?: boolean; requested?: boolean; reason?: string; devices?: { name: string; description: string; memoryFree: number; memoryTotal: number }[] } };
  generate(o: LlmOptions & { prompt: string }): Promise<LlmResult>;
  /** Usa o modelo de conversa do próprio arquivo (ou ChatML). */
  chat(messages: { role: 'system' | 'user' | 'assistant'; content: string }[], o?: LlmOptions): Promise<LlmResult>;
  cancel(): Promise<any>;
  tokenize(text: string): Promise<number[]>;
  /** Só com {embeddings: true}. Vetor normalizado. */
  embed(text: string): Promise<Float32Array>;
  close(): Promise<any>;
}
interface QuilLlm {
  /** [testado] */
  info(): Promise<{ supported: boolean; engine: string; maxModelBytes: number; recommendedThreads: number; models: { path: string; size: number }[] }>;
  /**
   * (4.12.0) Cabe neste aparelho? Lê só o cabeçalho do .gguf, na hora. Chame ANTES de load e mostre `message` quando o veredito não for 'good'. [testado]
   */
  check(path: string, o?: { scope?: 'private' | 'all'; contextSize?: number }): Promise<{ ok: boolean; verdict: 'good' | 'tight' | 'no'; message: string; needBytes: number; availableBytes: number;
    contextSize: number; maxContextSize: number; architecture: string; quantization: string; layers: number; hasChatTemplate: boolean; embeddings: boolean }>;
  /** (4.12.0) A gramática GBNF de um JSON Schema, para ver ou ajustar. */
  grammar(schema: LlmSchema): string;
  /** GGUF da pasta do app, num processo isolado (um por app; em 32 bits só até 1 GB, não testado). Erros: unsupported, not_found, model_error, too_large, busy, timeout. [testado em 64 bits] */
  /** gpu: false (padrão) | true (exige Vulkan; falha sem GPU) | 'auto' (tenta a GPU, senão CPU). Vulkan só nos 64 bits e Android 9+. [GPU testada no emulador] */
  load(path: string, o?: { scope?: 'private' | 'all'; contextSize?: number; threads?: number; embeddings?: boolean; timeout?: number; gpu?: boolean | 'auto'; gpuLayers?: number }): Promise<LlmModel>;
}

// ====================================================================== widgets, saúde, VPN, realidade aumentada (3.5.0)

/** (4.12.0) Lugar que se toca. Sem `run`, abre o app com o id em Quil.app.launchAction(); com `run`, roda aquele agendamento sem abrir nada. */
interface WidgetSpot { id?: string; label?: string; title?: string; subtitle?: string; trailing?: string; icon?: string; on?: boolean; run?: string }
interface WidgetContent {
  /** (4.12.0) Nome do widget; um app pode ter até 20. Sem id = 'main'. */ id?: string;
  title?: string; trailing?: string; text?: string; lines?: string[]; progress?: number;
  /** Formato antigo de botão único (continua valendo). */ action?: string;
  /** (4.12.0) Emoji ou arquivo do app. */ icon?: string; value?: string; unit?: string;
  chart?: number[]; chartType?: 'line' | 'bar';
  /** Andam sozinhos na tela inicial, sem gastar bateria nem precisar do app. */ clock?: boolean | string; timer?: { until: number } | { since: number };
  items?: (string | WidgetSpot)[]; buttons?: (string | WidgetSpot)[];
  /** Desenho livre: canvas, Blob, data: ou arquivo do app; grid põe áreas de toque por cima. */ image?: any; fit?: 'cover' | 'contain';
  grid?: { columns: number; rows: number; actions: (string | WidgetSpot | null)[] };
  background?: string; color?: string; accent?: string;
  /** Toque fora de botões e itens. */ open?: string; run?: string;
}
interface QuilWidgets {
  /** Permissão: widgets. Publica o conteúdo de um widget -> quantas cópias dele estão na tela. [testado] */
  update(o: WidgetContent): Promise<{ widgets: number }>;
  /** Pede ao launcher para fixar um widget (o usuário confirma). Permissão: widgets. [testado] */
  pin(o?: string | { id?: string; size?: 'small' | 'medium' | 'large' }): Promise<{ requested: boolean }>;
  info(): Promise<{ pinSupported: boolean; widgets: number; published: string[]; placed: { id: string; widget: number }[] }>;
  /** Apaga o conteúdo de um widget; sem id, de todos. */
  clear(id?: string): Promise<any>;
}

type HealthType = 'steps' | 'heartRate' | 'weight' | 'exercise' | 'distance';
type Instante = number | Date;
type HealthWrite =
  | { type: 'steps'; start: Instante; end: Instante; count: number }
  | { type: 'distance'; start: Instante; end: Instante; meters: number }
  | { type: 'weight'; time: Instante; kg: number }
  | { type: 'heartRate'; start: Instante; end: Instante; samples: { time: Instante; bpm: number }[] }
  | { type: 'exercise'; start: Instante; end: Instante; exercise?: 'walking' | 'running' | 'biking' | 'hiking' | 'swimming' | 'strength' | 'yoga' | 'other'; title?: string };

interface QuilHealth {
  /** Conexão Saúde do Android 14+. -> tipos já autorizados no Android. [testado] */
  status(): Promise<{ available: boolean; types: HealthType[]; androidRead: HealthType[]; androidWrite: HealthType[]; exerciseTypes: string[] }>;
  /** Abre a autorização do Android. Permissões: health.read / health.write. Erro: unsupported antes do Android 14. */
  request(o: { read?: HealthType[]; write?: HealthType[] }): Promise<{ read: HealthType[]; write: HealthType[] }>;
  /** Registros (padrão: últimos 7 dias; até 1000). Permissão: health.read. Erros: android_permission_denied, health_error. */
  read(type: HealthType, o?: { from?: Instante; to?: Instante; limit?: number }): Promise<any[]>;
  /** Soma de passos ou metros sem contar em dobro entre aplicativos (padrão: últimas 24 h). Permissão: health.read. */
  total(type: 'steps' | 'distance', o?: { from?: Instante; to?: Instante }): Promise<number>;
  /** Grava até 500 registros no passado -> ids. Permissão: health.write. */
  write(records: HealthWrite | HealthWrite[]): Promise<string[]>;
}

interface VpnStatus { active: boolean; busy: boolean; allApps?: boolean; rxBytes?: number; txBytes?: number; lastHandshake?: number }

interface VpnConnection extends Emitter, VpnStatus { sid: string; servers: string[]; stop(): Promise<boolean> }

interface QuilVpn {
  /** Par de chaves WireGuard (guarde a privada em Quil.secrets). */
  keypair(): Promise<{ privateKey: string; publicKey: string }>;
  /**
   * Liga um túnel com a configuração wg-quick. Por padrão SÓ o tráfego do Quil passa pela VPN (as linhas
   * IncludedApplications/ExcludedApplications do texto são ignoradas); allApps:true leva o aparelho inteiro.
   * O usuário confirma no Quil e no Android. Desliga ao fechar o app, salvo keep:true. Permissão: vpn.
   * Evento 'down'. [testado] Erros: bad_args, busy, vpn_error, cancelled.
   */
  start(o: { config: string; allApps?: boolean; keep?: boolean }): Promise<VpnConnection>;
  stop(): Promise<boolean>;
  status(): Promise<VpnStatus>;
}

/** (4.12.0) Mundo em metros, Y para cima, origem onde a sessão começou; matrizes de 16 números por colunas, como WebGL e three.js. */
interface ArHit { kind: string; distance: number; position: [number, number, number]; normal: [number, number, number]; matrix: number[]; /** true: chão estimado pelos sensores, sem ARCore. */ estimated?: boolean }
interface ArAnchor { id: string; matrix: number[]; position: [number, number, number]; remove(): Promise<any> }
interface ArSession {
  /** O que de fato abriu: 'arcore' (câmera nativa atrás da página), 'sensors' (câmera + giroscópio) ou '3d' (sem câmera). */
  mode: 'arcore' | 'sensors' | '3d'; view: number[]; projection: number[]; tracking: boolean; light: any; surfaces: any[]; floorY: number | null;
  /** O que existe naquele ponto da tela (0 a 1; padrão: o centro), do mais perto ao mais longe. */
  hit(x?: number, y?: number): Promise<ArHit[]>;
  /** Prende um ponto do mundo; a matriz acompanha as correções. null = não há superfície ali. */
  anchor(x?: number, y?: number): Promise<ArAnchor | null>;
  /** Mede um ponto da tela a cada quadro, sem esperar resposta. */
  watch(x?: number, y?: number): { last(): ArHit | null; move(x: number, y: number): void; stop(): void };
  /** Foto da câmera com o canvas por cima (JPEG). */
  photo(canvas?: HTMLCanvasElement, draw?: () => void): Promise<Blob>;
  stop(): Promise<any>;
  on(event: 'frame' | 'tracking' | 'error' | 'end', fn: (d?: any) => void): any;
}
interface ArItem { object: any; model?: any; placed: boolean; animations: string[]; place(where: ArHit | [number, number, number]): void; play(name: string): void; remove(): void }
interface ArScene {
  THREE: any; scene: any; camera: any; renderer: any; session: ArSession; items: ArItem[];
  add(o: { model?: string; shape?: string; image?: string; text?: string; object?: any; /** metros, o maior lado */ size?: number; at?: 'tap' | 'center' | [number, number, number];
    draggable?: boolean; resizable?: boolean; spin?: boolean; animation?: string; shadow?: boolean; onclick?: (item: ArItem) => void }): Promise<ArItem>;
  photo(): Promise<Blob>; stop(): Promise<any>;
  on(event: 'tap' | 'placed' | 'error' | 'end', fn: (d?: any) => void): any;
}

interface QuilAr {
  /** ARCore disponível e instalado? Sem ele, session/scene/show usam câmera + sensores, ou 3D: não bloqueie o app por isso. */
  status(): Promise<{ supported: boolean; installed: boolean; state: string }>;
  /**
   * (4.12.0) Vitrine completa numa linha: `await Quil.ar.show({ model: 'cadeira.glb', title: 'Cadeira', size: 0.9 })`. Traz instruções, foto e
   * fechar; resolve ao fechar. Precisa de `runtimes: ["three"]` e da permissão camera. [testado no emulador com sensores e em 3D; ARCore não]
   */
  show(o: { model?: string; shape?: string; image?: string; text?: string; title?: string; size?: number; mode?: 'auto' | 'arcore' | 'sensors' | '3d' }): Promise<{ mode: string; placed: boolean; photos: Blob[] }>;
  /** (4.12.0) Cena pronta com three.js: luz, sombra, gestos (um dedo move, dois giram e mudam o tamanho) e modelos. Precisa de `runtimes: ["three"]`. */
  scene(o?: { mode?: 'auto' | 'arcore' | 'sensors' | '3d'; over?: boolean; shadows?: boolean; onframe?: (scene: ArScene, seconds: number) => void }): Promise<ArScene>;
  /** (4.12.0) Baixo nível: você desenha. O WebXR (`navigator.xr`, `immersive-ar`) funciona sobre a mesma sessão. */
  session(o?: { mode?: 'auto' | 'arcore' | 'sensors' | '3d'; depth?: boolean; over?: boolean }): Promise<ArSession>;
  /**
   * Tela de medição: o usuário marca pontos em superfícies; o app recebe posições e distâncias em metros (nunca a
   * imagem). Permissão: camera. maxPoints de 1 a 100 (padrão 20); fora disso bad_args antes de pedir a câmera (4.12.0).
   * [não validado: o emulador usado não cria sessões ARCore]
   */
  measure(o?: { maxPoints?: number }): Promise<{ points: { x: number; y: number; z: number }[]; segments: number[]; total: number; planes: number; tracking: boolean }>;
}

// ====================================================================== entrar, interface, oficina e continuidade (4.12.0)

interface LoginUser {
  /** Só deste app: outro app vê outro id para a mesma pessoa. */ id: string; name: string; emoji?: string; picture?: string | null;
  /** Dados deste usuário neste aparelho (JSON); outro perfil no mesmo app vê os dele. */
  storage: { get(key: string, fallback?: any): any; set(key: string, value: any): void; remove(key: string): void; keys(): string[]; clear(): void };
  token?: string; publicKey?: any;
  /** Token ES256 novo; um servidor seu pode conferir com publicKey. ttl em segundos (3600). */
  getToken(o?: { nonce?: string; audience?: string; ttl?: number }): Promise<{ token: string; publicKey: any; keyId: string; expiresAt: number }>;
  /** Pede o PIN ou a digital do perfil de novo. Sem bloqueio no perfil: erro no_lock. */
  verify(o?: { nonce?: string; audience?: string; ttl?: number }): Promise<any>;
  logout(): Promise<any>;
}
interface QuilLogin {
  /**
   * `const user = await Quil.login();` — quem já entrou volta direto; senão o Quil mostra a tela de perfis. Sem servidor, sem senha no app e sem
   * permissão. Cancelar rejeita com code 'cancelled'. Não é conta Google nem de rede social: para essas, Quil.accounts. [testado]
   */
  (o?: { switchUser?: boolean; nonce?: string; audience?: string; ttl?: number }): Promise<LoginUser>;
  /** Quem está conectado (ou null), sem mostrar nada. */
  current(): Promise<LoginUser | null>;
  /** Sai do perfil neste app; 'change' chega com null. Os dados guardados do perfil ficam. */
  logout(): Promise<any>;
  on(event: 'change', fn: (user: LoginUser | null) => void): any;
  off(event: 'change', fn: any): any;
}

type InterfaceAction = 'open' | 'search' | 'import' | 'organize' | 'update' | 'export' | 'original';
interface InterfaceApp { id: string; name: string; version: string; description: string; favorite: boolean; folder: string | null; order: number; installedAt: number; updatedAt: number | null; openedAt: number | null; size: number; hasIcon: boolean; hasScreen: boolean; self: boolean }
interface QuilInterface {
  /** essential: as ações que ready() exige; screens: as telas de native(). */
  status(): Promise<{ active: boolean; trial: boolean; running: boolean; essential: InterfaceAction[]; screens: string[] }>;
  /** Pede para ESTE app ser a tela do Quil: confirmação, 30 segundos de experiência e só fica se a pessoa aceitar. [testado no emulador] */
  apply(): Promise<any>;
  /** Chame quando a tela já funciona. Sem isto em 12 s, sem uma ação essencial ou se a página cair, a interface original volta sozinha. */
  ready(o: { actions: InterfaceAction[] | Partial<Record<InterfaceAction, Function>> }): Promise<any>;
  apps(): Promise<{ apps: InterfaceApp[]; folders: { id: string; name: string; emoji: string; parent: string | null }[] }>;
  /** data URL ou null. 'screen' = a última tela do app. */
  picture(id: string, kind?: 'icon' | 'screen'): Promise<string | null>;
  open(id: string): Promise<any>;
  /** Importar, exportar, permissões e ajustes continuam sendo telas do Quil: abra-as por aqui (o id do app em 'update', 'details' e 'export'). */
  native(screen: 'import' | 'update' | 'details' | 'export' | 'permissions' | 'settings' | 'processes' | 'models' | 'tools' | 'widgets' | 'launchers' | 'limitations' | 'feedback' | 'skill' | 'agent' | 'help' | 'about' | 'games' | 'create' | 'performance' | 'files' | 'linux' | 'reading' | 'central' | 'original', id?: string): Promise<any>;
  favorite(apps: string | string[], on?: boolean): Promise<any>;
  /** null = fora de pastas. */
  move(apps: string | string[], folder: string | null): Promise<any>;
  reorder(apps: string[]): Promise<any>;
  createFolder(o: { name: string; emoji?: string; parent?: string }): Promise<string>;
  renameFolder(id: string, o: { name: string; emoji?: string }): Promise<any>;
  moveFolder(id: string, parent: string | null): Promise<any>;
  /** Desfaz a pasta: os apps dela sobem um nível, nenhum é apagado. */
  removeFolder(id: string): Promise<any>;
  onChange(fn: () => void): Promise<Stoppable>;
}

interface ForgeDiagnostic { line: number; col?: number; message: string; severity: 'error' | 'warning' | 'info'; path?: string }
/** O que o módulo do motor exporta em `create(host)`. Devolva só o que souber fazer. */
interface EngineInstance { load?(project: any): any; frame?(dt: number, t: number): void; resize?(width: number, height: number, dpr: number): void; event?(e: any): void; save?(): any; restore?(state: any): void; stop?(): any }
interface EngineHost { canvas: HTMLCanvasElement; project: any; size: { width: number; height: number; dpr: number }; clock: { now(): number; fixed: number }; audio(): AudioContext; files(path: string): string; emit(name: string, data?: any): void; quality: string }
interface QuilForge {
  /** Linguagens e motores que os apps instalados oferecem (campos `languages` e `engines` do manifesto deles). */
  list(): Promise<{ languages: { id: string; name: string; version: string; extensions: string[]; app: string; from: string }[]; engines: { id: string; name: string; version: string; handles: string[]; app: string; from: string }[]; pinned: any[] }>;
  /**
   * Compila num processo isolado, sem rede nem dados. language: de um app instalado; compiler: arquivo deste app; code: o texto do compilador, que
   * define `compile(input)`. Erro de sintaxe do programa NÃO rejeita: vem em diagnostics com ok false. [testado]
   */
  compile(o: { language?: string; from?: string; compiler?: string; code?: string; source: string; path?: string; files?: Record<string, string>; options?: any; timeout?: number }):
    Promise<{ ok: boolean; js?: string; wasm?: any; html?: string; map?: any; diagnostics: ForgeDiagnostic[] }>;
  /** Liga um motor (módulo ES que exporta `create(host)`) a um projeto. A versão fica fixada no app até update: true. [testado] */
  engine(o: { id?: string; module?: string | { create(host: EngineHost): EngineInstance | Promise<EngineInstance> }; version?: string; from?: string; update?: boolean; canvas: Element; project?: any; fps?: number; state?: any; input?: boolean; quality?: string }):
    Promise<{ engine: any; version: string; instance: EngineInstance; on(name: string, fn: (d: any) => void): () => void; start(): any; pause(): any; step(dt: number): any; save(): Promise<any>; stop(): Promise<any> }>;
  /** Tira o motor fixado deste projeto. */
  removeEngine(id: string): Promise<boolean>;
}

interface QuilSession {
  /**
   * fn() -> estado que cabe em JSON (até 2 MB). O Quil chama ao esconder o app, antes de enviar e (4.13.0) antes de trocar de perfil de Quil.login. Quil.fs,
   * Quil.sql e, desde a 4.13.0, o que o navegador guarda (localStorage, IndexedDB, OPFS, caches) vão junto sozinhos; permissões e Service Workers não. [testado no emulador]
   */
  onSave(fn: () => any): void;
  /** Ao abrir, se houver sessão guardada, e (4.13.0) quando outra pessoa entra: switched, com state null se ela não tem nada. moved: chegou de outro aparelho agora; missing: recursos de lá que faltam aqui. */
  onRestore(fn: (state: any, info: { at: number; moved: boolean; switched?: boolean; from?: any; here: { tier: string; choices: any; form: string; screen: any; features: string[] } | null; missing: string[] }) => any): Promise<boolean>;
  /** Guarda já: o estado dado, ou o de onSave. save(null) apaga. */
  save(state?: any): Promise<any>;
  /** (4.13.0) A sessão não pôde ser guardada ou devolvida (too_large, no_space ou erro do próprio app). O Quil não grava por cima da anterior. */
  onError(fn: (e: { code: string; message: string }) => void): void;
  /** Abre a tela do Quil para continuar em outro aparelho (código na tela ou arquivo). */
  send(): Promise<any>;
}

/** O que vale agora. fps null = o ritmo da tela; scale multiplica o devicePixelRatio; reduced 0..3 = quanto o Quil já cedeu por calor ou bateria. reasons: frases em português, prontas para mostrar (explicam o modo também, não só uma redução). */
interface PerformancePlan { mode: 'automatico' | 'economia' | 'equilibrado' | 'sustentado' | 'personalizado'; fps: number | null; scale: number; threads: number; limited: boolean; locked?: boolean; reduced?: number; reasons: string[] }
interface QuilPerformance {
  /** requestAnimationFrame, devicePixelRatio e hardwareConcurrency já seguem o perfil sozinhos: use isto só para ajustar qualidade, sombras ou partículas. [testado] */
  current(): PerformancePlan;
  /** A pessoa trocou o perfil ou o aparelho esquentou. Devolve a função que para de avisar. Um laço de desenho dentro de um Worker precisa disto. */
  onChange(fn: (plan: PerformancePlan) => void): () => void;
  /** A última medição, se o Quil está medindo (Detalhes > Desempenho); senão null. Tempos em ms. */
  stats(): { fps: number; p50: number; p95: number; p99: number; worst: number; janks: number; frames: number; animates: boolean; [k: string]: any } | null;
  /** Diz ao medidor quem desenha de verdade quando não é a página (um emulador, um motor nativo). '' volta ao automático. */
  renderer(name: string): void;
}

interface QuilCompat {
  /**
   * Para apps que abrem programas (emulador, motor): uma linha por abertura, com o aparelho, a GPU e a versão do Quil anotados pelo próprio Quil.
   * opened: true chega no máximo a "iniciou"; "jogável" e "validado" só a pessoa afirma, na tela do Quil. Anote ao abrir; com o `id` devolvido,
   * a chamada seguinte completa a mesma linha. O tempo de jogo da biblioteca o Quil conta sozinho. [testado]
   */
  record(r: { engine: string; opened: boolean; seconds?: number; failure?: string; setup?: object; id?: number }): Promise<{ id: number; state: string }>;
  list(): Promise<{ state: string; label: string; engine: string; setup: any; device: any; seconds: number; failure: string; at: number; byPerson: boolean }[]>;
}

// ====================================================================== dados

interface QuilCrypto {
  /** Chave no Android Keystore (não exportável). auth:true exige Quil.auth.confirm nos 30 s anteriores. [testado] */
  createKey(alias: string, o?: { type?: 'aes' | 'hmac' | 'ec' | 'rsa'; auth?: boolean; overwrite?: boolean }): Promise<any>;
  listKeys(): Promise<{ alias: string; type: string; auth: boolean }[]>;
  deleteKey(alias: string): Promise<boolean>;
  publicKey(alias: string): Promise<{ spki: string; pem: string; algorithm: string }>;
  /** AES-GCM {iv,data} ou RSA-OAEP (até 190 bytes). Erros: auth_required, bad_key_type. */
  encrypt(alias: string, data: Bytes, o?: { aad?: Bytes }): Promise<{ algorithm: string; iv: Uint8Array | null; data: Uint8Array }>;
  decrypt(alias: string, box: { iv?: Uint8Array | null; data: Uint8Array }, o?: { aad?: Bytes }): Promise<Uint8Array>;
  /** ECDSA-SHA256 (DER), RSA-PSS ou HMAC-SHA256 conforme a chave. */
  sign(alias: string, data: Bytes): Promise<Uint8Array>;
  verify(key: string | { publicKey: string | Uint8Array; type?: 'ec' | 'rsa' }, data: Bytes, signature: Bytes): Promise<boolean>;
  hashFile(path: string, o?: Scope & { algorithm?: 'SHA-256' | 'SHA-1' | 'SHA-384' | 'SHA-512' | 'MD5' }): Promise<{ algorithm: string; hex: string; size: number }>;
  /** Hash em memória (WebCrypto) em hexadecimal. */
  hash(data: Bytes, algorithm?: string): Promise<string>;
  /** Síncrona. */
  randomBytes(n?: number): Uint8Array;
}

interface QuilAuth {
  available(): Promise<{ deviceSecure: boolean; biometric: boolean }>;
  /** Digital/rosto/PIN do Android. Erro: auth_unavailable sem bloqueio de tela. [parcial: diálogo não validado] */
  confirm(o?: { title?: string; subtitle?: string }): Promise<boolean>;
}

interface QuilSecrets {
  /**
   * Cofre cifrado por app (chave no Keystore). Valores até 64 KB; 500 itens. [testado]
   * (3.5.0) Regras opcionais: hosts (só entra em cabeçalhos para esses destinos, via placeholder; fica não legível pelo
   * JavaScript), exportable:false, auth:true (exige bloqueio de tela e autenticação recente), expiresAt.
   * Erros: secret_not_exportable, secret_host_denied, secret_expired, auth_required, auth_unavailable.
   */
  set(key: string, value: string, o?: { hosts?: string[]; exportable?: boolean; auth?: boolean; expiresAt?: number | Date }): Promise<any>;
  get(key: string): Promise<string | null>;
  /** (3.5.0) Regras do segredo, sem o valor; null se não existe. */
  info(key: string): Promise<{ hosts: string[]; exportable: boolean; auth: boolean; expiresAt: number; updatedAt: number } | null>;
  /**
   * (3.5.0) Síncrona: texto '{{secret:nome}}' para pôr num cabeçalho de http.fetch/stream, download ou ws; o Quil troca
   * pelo valor só para destinos permitidos (https ou o próprio aparelho) e não o repassa em redirecionamento. [testado]
   */
  placeholder(key: string): string;
  setJSON(key: string, value: any, o?: { hosts?: string[]; exportable?: boolean; auth?: boolean; expiresAt?: number | Date }): Promise<any>;
  getJSON(key: string): Promise<any>;
  delete(key: string): Promise<boolean>;
  keys(): Promise<string[]>;
  clear(): Promise<any>;
  /** Nova chave e recifragem -> quantidade. */
  rotate(): Promise<number>;
}

type ArchiveOptions = Scope & { toScope?: 'private' | 'all'; overwrite?: boolean; maxBytes?: number; maxEntries?: number; /** (4.13.0) */ password?: string };

interface QuilArchive {
  /**
   * Lê zip, tar, gz e, desde a 4.13.0, 7z, rar (4 e 5), bz2, xz, cab, lha, iso e cpio, num processo isolado. Arquivo dividido (.part1.rar,
   * .r00, .7z.001, .zip.001): passe qualquer parte. Senha: zip (inclusive AES) e 7z; RAR com senha não abre (erro unsupported_encryption; senha que falta ou está errada nos outros: password). Proteção contra Zip Slip e bombas. [testado]
   */
  list(path: string, o?: ArchiveOptions): Promise<{ entries: { name: string; size: number; isDir: boolean; encrypted?: boolean; modified?: number }[]; count: number; format: string; truncated: boolean; bytes?: number; encrypted?: boolean; volumes?: number }>;
  /** (4.13.0) Lê tudo e confere as somas do formato, sem gravar nada. [testado] */
  test(path: string, o?: ArchiveOptions): Promise<{ ok: boolean; files?: number; bytes?: number; format?: string; error?: string }>;
  /** Tudo ou nada: falha ou cancelamento não deixa metade. only (4.13.0): só estes nomes ou pastas. */
  extract(path: string, to: string, o?: ArchiveOptions & { only?: string[] }): Promise<{ files: number; bytes: number; skipped: string[] }>;
  /** Formato pela extensão ou por format. 7z (4.13.0) aceita password (AES-256). RAR não se cria: o formato não permite. */
  create(paths: string | string[], to: string, o?: ArchiveOptions & { format?: 'zip' | 'tar' | 'tar.gz' | '7z' }): Promise<{ files: number; bytes: number; size: number }>;
}

interface QuilBackup {
  /** Arquivos privados + bancos deste app (feche os bancos). password cifra (mín. 8). Não inclui segredos nem localStorage. [testado] */
  export(o: { path?: string; downloadName?: string; password?: string }): Promise<{ path: string; bytes: number; encrypted: boolean }>;
  /** replace (padrão true) troca as pastas presentes no backup; false grava por cima. Falha não apaga o que havia. */
  import(path: string, o?: { password?: string; replace?: boolean; allowOtherApp?: boolean; scope?: 'private' | 'all' }): Promise<{ files: number; from: string; created: number }>;
}

interface VectorStore {
  add(id: string, vector: number[] | Float32Array, meta?: any): Promise<any>;
  addMany(items: { id: string; vector: number[] | Float32Array; meta?: any }[]): Promise<any>;
  get(id: string): Promise<{ id: string; meta: any } | null>;
  remove(id: string): Promise<any>;
  clear(): Promise<any>;
  count(): Promise<number>;
  search(vector: number[] | Float32Array, o?: { k?: number; filter?: Record<string, any> | ((meta: any) => boolean); minScore?: number }): Promise<{ id: string; score: number; meta: any }[]>;
  close(): Promise<any>;
}

interface QuilVector {
  /** Coleção persistente com busca por cosseno (exata). [testado] */
  open(name: string): Promise<VectorStore>;
}

interface AiClient {
  models(): Promise<any[]>;
  chat(messages: { role: string; content: any }[], o?: { model?: string; temperature?: number; maxTokens?: number; onToken?: (t: string, total: string) => void; signal?: AbortSignal; params?: object }): Promise<{ content: string; response?: any }>;
  embed(input: string | string[], o?: { model?: string }): Promise<number[][]>;
}

interface QuilAi {
  /** APIs no padrão OpenAI (llama-server/Ollama no computador, na rede ou no Linux do Quil; provedores na nuvem). [parcial: testado com servidor de teste] Síncrona. */
  client(o?: { baseUrl?: string; apiKey?: string; apiKeySecret?: string; model?: string; embeddingModel?: string; headers?: Record<string, string>; timeout?: number }): AiClient;
}

// ====================================================================== pessoais

/** accuracy = horizontal (m). (V5) verticalAccuracy (m), speedAccuracy (m/s), bearingAccuracy (graus), ageMs (idade da posição pelo relógio monotônico). */
interface Position { latitude: number; longitude: number; accuracy: number | null; altitude: number | null; verticalAccuracy: number | null; speed: number | null;
  speedAccuracy: number | null; bearing: number | null; bearingAccuracy: number | null; time: number; elapsedRealtimeNanos: number; ageMs: number; provider: string; mock: boolean; }

interface QuilLocation {
  status(): Promise<{ enabled: boolean; providers: string[] }>;
  /** Permissão: location. Erros: location_disabled, timeout. [testado] */
  get(o?: { accuracy?: 'fine' | 'coarse'; maxAge?: number; timeout?: number }): Promise<Position>;
  watch(o: { accuracy?: 'fine' | 'coarse'; interval?: number; minDistance?: number; provider?: string }, fn: (p: Position) => void): Promise<Stoppable>;
  /** Metros (haversine). Síncrona. */
  distance(a: { latitude: number; longitude: number }, b: { latitude: number; longitude: number }): number;
  geofence(area: { latitude: number; longitude: number; radius: number }, handlers: { onEnter?: (p: Position) => void; onExit?: (p: Position) => void }, o?: object): Promise<Stoppable>;
  /** Síncrona. */
  toGpx(points: Position[], name?: string): string;
}

interface Contact { id?: string; name: string; phones: string[]; emails: string[]; }

interface QuilContacts {
  /** Permissão: contacts.read (+ Android). [testado; pick e openEditor não exercitados] */
  list(o?: { query?: string; limit?: number; offset?: number }): Promise<{ contacts: Contact[]; total: number }>;
  /** Seletor do Android (sem acesso à agenda inteira). */
  pick(type?: 'phone' | 'email'): Promise<{ name: string; phone?: string; email?: string }>;
  /** Permissão: contacts.write. [testado] */
  add(c: { name: string; phones?: string[]; phone?: string; emails?: string[]; email?: string; note?: string }): Promise<{ rawContactId: string }>;
  openEditor(c?: { name?: string; phone?: string; email?: string }): Promise<{ saved: boolean }>;
  /** Síncrona. */
  toVCard(list: Contact | Contact[]): string;
  /** Síncrona. */
  parseVCard(text: string): Contact[];
}

interface CalendarEvent { id: string; title: string; start: number; end: number; allDay: boolean; location: string; description: string; calendarId: string; }
type EventInput = { calendarId?: string; title?: string; start?: number | Date; end?: number | Date; allDay?: boolean; location?: string; description?: string; reminderMinutes?: number; rrule?: string };

interface QuilCalendar {
  /** Permissões: calendar.read / calendar.write. [testado] */
  list(): Promise<{ id: string; name: string; account: string; color: string; writable: boolean; primary: boolean }[]>;
  events(o?: { from?: number | Date; to?: number | Date; calendarId?: string; limit?: number }): Promise<CalendarEvent[]>;
  createCalendar(name?: string): Promise<{ id: string }>;
  create(e: EventInput & { title: string; start: number | Date }): Promise<{ id: string }>;
  update(id: string, e: EventInput): Promise<{ updated: number }>;
  /** Pede confirmação. */
  delete(id: string): Promise<{ deleted: number }>;
  openEditor(e?: EventInput): Promise<any>;
}

// ====================================================================== aparelho

interface QuilSensors {
  list(): Promise<{ type: string; name: string; vendor: string; maxRange: number; resolution: number; minDelayUs: number; permission: string }[]>;
  /** Permissões: sensors, sensors.body (heart_rate), sensors.activity (step_*). Erro: sensor_unavailable. [testado] */
  watch(type: 'accelerometer' | 'gyroscope' | 'magnetometer' | 'gravity' | 'linear_acceleration' | 'rotation_vector' | 'game_rotation_vector' | 'geomagnetic_rotation_vector' | 'light' | 'proximity' | 'pressure' | 'humidity' | 'temperature' | 'step_counter' | 'step_detector' | 'heart_rate', o: { hz?: number }, fn: (r: { t: number; values: number[]; x: number; y: number; z: number; accuracy: number; type: string }) => void): Promise<{ sid: string; hz: number; sensor: string; stop(): Promise<any> }>;
}

interface QuilDevice {
  info(): Promise<{ manufacturer: string; model: string; androidSdk: number; androidRelease: string; locale: string; timezone: string; screen: any; cpuCores: number; memoryMb: number; battery?: { level: number; charging: boolean }; network?: { type: string; metered: boolean } }>;
  vibrate(msOrPattern: number | number[]): Promise<{ vibrated: boolean }>;
  cancelVibration(): Promise<any>;
  /** [testado] */
  resources(): Promise<{ memory: { totalBytes: number; availableBytes: number; low: boolean }; storage: { totalBytes: number; freeBytes: number }; thermal: string; powerSave: boolean; interactive: boolean; ignoringBatteryOptimizations: boolean }>;
  capabilities(): Promise<{ abis: string[]; pageSizeBytes: number; hardware: Record<string, boolean>; features: string[] }>;
  telephony(): Promise<{ phoneType: string; operator: string; country: string; simOperator: string; simReady: boolean; roaming: boolean }>;
  /** Lanterna; apaga ao fechar o app. Erro: unsupported, busy. */
  torch(): Promise<{ off(): Promise<any> }>;
}

interface QuilScreen {
  keepOn(on?: boolean): Promise<any>;
  orientation(mode: 'auto' | 'portrait' | 'landscape' | 'portrait-reverse' | 'landscape-reverse' | 'sensor'): Promise<any>;
  /**
   * Pede tela cheia (barras do sistema escondidas, conteúdo até o recorte). É um PEDIDO: a escolha do usuário em Detalhes ("Sempre"
   * ou "Nunca") e o botão "Sair da tela cheia" valem mais. Resolve com o que vale agora (o mesmo de `Quil.display.info().window`).
   * Para abrir já em tela cheia, sem esperar o script, declare `"display": "immersive"` no manifesto. (4.8.0: a resposta antes era vazia.)
   */
  immersive(on?: boolean): Promise<WindowInfo>;
  /** Foto da tela do PRÓPRIO app -> PNG/JPEG em fs. [testado] */
  capture(path?: string): Promise<{ path: string; width: number; height: number; size: number }>;
  record: QuilScreenRecord;
}

interface RecordResult { ok: boolean; reason: 'user' | 'app' | 'max_duration' | 'system' | 'revoked' | 'closed' | 'error' | 'destroyed'; path: string | null; size: number; durationMs: number }

interface QuilScreenRecord {
  /**
   * (3.5.0) Grava a tela do aparelho em MP4. O Android pede consentimento a CADA gravação; notificação com Parar.
   * Permissão: screen.record (+ microphone com audio). Padrões: 300 s, lado maior 1280, 30 fps. [testado]
   * Erros: busy, cancelled, record_error.
   */
  start(o?: { path?: string; audio?: boolean; maxSeconds?: number; maxSide?: number; fps?: number; bitrate?: number }): Promise<{ sid: string; path: string; done: Promise<RecordResult>; stop(): Promise<RecordResult> }>;
  stop(): Promise<RecordResult>;
  status(): Promise<{ recording: boolean; busy: boolean }>;
}

interface QuilEvents {
  /** fn(tipo, dados). Tipos: network, battery, power, screen, thermal, memory, audio. [testado] */
  on(types: string[] | null, fn: (type: string, data: any) => void): Promise<Stoppable>;
}

interface QuilSystem {
  openUrl(url: string): Promise<any>;
  /** wifi, bluetooth, location, nfc, battery, display, sound, storage, date, accessibility, security, data, airplane, notifications, app, tts */
  settings(page?: string): Promise<any>;
  /** Abre o discador (o usuário liga). Códigos com * ou # são recusados. */
  dial(number: string): Promise<any>;
  composeSms(number: string, body?: string): Promise<any>;
  composeEmail(o: { to?: string | string[]; subject?: string; body?: string }): Promise<any>;
  /** Abre um arquivo do app em outro aplicativo. */
  openFile(path: string, o?: Scope & { mime?: string }): Promise<any>;
}

interface QuilShare {
  text(text?: string, url?: string): Promise<{ shown: boolean }>;
  /** Compartilha arquivos do app (cópia temporária, até 512 MB). */
  file(paths: string | string[], o?: Scope & { text?: string }): Promise<{ shown: boolean }>;
}

interface QuilPrint {
  /** Diálogo de impressão/PDF do Android com a página atual (use CSS @media print). */
  page(name?: string): Promise<any>;
}

interface QuilMedia {
  /** [testado] */
  imageInfo(path: string, o?: Scope): Promise<{ width: number; height: number; mime: string; size: number; exif?: Record<string, any> }>;
  transform(path: string, to: string, o?: Scope & { resize?: { width?: number; height?: number; maxSide?: number }; crop?: { x: number; y: number; width: number; height: number }; rotate?: number; flipHorizontal?: boolean; flipVertical?: boolean; grayscale?: boolean; brightness?: number; contrast?: number; saturation?: number; format?: 'png' | 'jpeg' | 'webp'; quality?: number }): Promise<{ path: string; width: number; height: number; size: number; format: string }>;
  videoInfo(path: string, o?: Scope): Promise<{ durationMs: number; width: number; height: number; rotation: number; bitrate: number; mime: string; hasAudio: boolean; hasVideo: boolean; title: string; artist: string }>;
  videoFrame(path: string, to: string, o?: { timeMs?: number; maxSide?: number; format?: string; quality?: number }): Promise<any>;
  pdfInfo(path: string, o?: Scope): Promise<{ pages: number }>;
  pdfPage(path: string, page: number, to: string, o?: { width?: number; format?: string; quality?: number }): Promise<any>;
  /** Imagem/vídeo/áudio para a galeria (pasta Quil). Permissão: storage.files. */
  saveToGallery(path: string, name?: string): Promise<{ saved: boolean; folder: string }>;
}

interface QuilSpeech {
  available(): Promise<{ available: boolean; onDevice: boolean }>;
  /** Permissão: microphone. Erros: speech_no_match, speech_silence, speech_network... [não validado] */
  listen(o?: { lang?: string; offline?: boolean; onPartial?: (text: string) => void; maxResults?: number; signal?: AbortSignal }): Promise<{ texts: string[]; confidence: number[] }>;
}

interface TtsOptions { lang?: string; /** name devolvido por voices() (erro: tts_voice) */ voice?: string; rate?: number; pitch?: number;
  /** (4.13.0) só na voz do Quil: timbre (de voices().variants), entonação, pausa entre palavras (ms) e SSML. */ variant?: string; range?: number; gap?: number; ssml?: boolean }
interface QuilTts {
  /**
   * engine (4.13.0): 'auto' (padrão) usa a voz do Android e, sem ela ou sem o idioma, a voz offline que vem no Quil (eSpeak NG); 'system' ou 'quil' fixam
   * uma. queue 'add' espera a fala anterior (voz do Quil). onWord marca a palavra sendo dita. [testado]
   */
  speak(text: string, o?: TtsOptions & { volume?: number; engine?: 'auto' | 'system' | 'quil'; queue?: 'now' | 'add'; onStart?: () => void; onWord?: (w: { start: number; end: number; word: string }) => void }):
    Promise<{ sid: string; engine: 'system' | 'quil'; voice: string; done: Promise<{ stopped: boolean }>; stop(): Promise<any>; /** só na voz do Quil */ pause(): Promise<any>; resume(): Promise<any>; volume(v: number): Promise<any> }>;
  voices(): Promise<{ engine: string; default: string; variants?: string[]; voices: { name: string; lang: string; quality?: number; offline: boolean; engine?: 'system' | 'quil' }[] }>;
  /** (4.13.0) Grava a fala num WAV dos arquivos do app, com a voz offline. [testado] */
  toFile(text: string, path: string, o?: TtsOptions & Scope): Promise<{ path: string; size: number; durationMs: number }>;
  /** (4.13.0) Alfabeto fonético (IPA) de um texto curto. [testado] */
  phonemes(text: string, o?: { lang?: string; voice?: string }): Promise<{ ipa: string; voice: string }>;
}

type CodeFormat = 'qr' | 'ean13' | 'ean8' | 'upca' | 'upce' | 'code128' | 'code39' | 'code93' | 'itf' | 'codabar' | 'datamatrix' | 'pdf417' | 'aztec';

interface QuilCamera {
  /** Foto pela câmera do sistema. Permissão: camera. Para vídeo ao vivo use getUserMedia. [parcial] */
  takePhoto(): Promise<File>;
  /**
   * (3.5.0) Tela de câmera nativa (CameraX): foto ou vídeo salvo na pasta privada. Permissão: camera
   * (+ microphone com audio). [testado] Erros: cancelled, camera_unavailable, camera_error.
   */
  capture(o?: { mode?: 'photo' | 'video'; lens?: 'back' | 'front'; flash?: 'off' | 'on' | 'auto'; zoom?: number; audio?: boolean; maxSeconds?: number; path?: string }): Promise<{ path: string; size: number; mode: string }>;
  /** (3.5.0) Leitor ao vivo: fecha no primeiro código encontrado. Permissão: camera. [parcial: leitura de código físico não validada] */
  scan(o?: { formats?: CodeFormat[]; lens?: 'back' | 'front'; zoom?: number; title?: string }): Promise<{ text: string; format: CodeFormat }>;
  /** (4.12.0) Desenha um código (sem permissão, offline): svg pronto para innerHTML e as linhas de 0 e 1. [testado] */
  encode(text: string, o?: { format?: CodeFormat; margin?: number }): Promise<{ svg: string; width: number; height: number; rows: string[] }>;
  /** (3.5.0) Lê um código de uma imagem do app (sem permissão). [testado] */
  decode(path: string, o?: Scope & { formats?: CodeFormat[] }): Promise<{ text: string; format: CodeFormat }[]>;
}

interface QuilClipboard {
  /** Permissão: clipboard. */
  read(): Promise<string>;
  write(text: string): Promise<any>;
}

interface QuilNotifications {
  /**
   * Permissão: notifications; 10 por minuto; mostra o nome do app. Mesma tag = substitui a anterior DO APP (tags de apps
   * diferentes nunca se misturam). (4.12.0) category: cada app tem as suas categorias no Android (o usuário silencia uma
   * ou o app inteiro; silenciada → channel_muted); progress: barra ({value,max} ou {indeterminate:true}, sem som a cada
   * atualização); actions: até 3 botões, lidos com onAction/takeActions (open:false não abre o app); group: agrupa só
   * dentro do app; visibility: na tela bloqueada, private (padrão: só "Nova notificação de <app>"), public ou secret;
   * image: arquivo do app (imageScope, padrão private; até 10 MB, reduzido a 1024 px) mostrado grande; messages: conversa
   * (até 10; from "" = o usuário); route: o toque no corpo abre o app e entrega {action: "abrir", route} em onAction. [testado no emulador]
   */
  show(o: {
    title?: string; body?: string; tag?: string;
    category?: 'geral' | 'mensagem' | 'lembrete' | 'progresso';
    progress?: { value?: number; max?: number; indeterminate?: boolean };
    /** (4.12.0) reply: true (ou o texto do campo) recebe resposta escrita na própria notificação; run: roda aquele agendamento sem abrir o app. */
    actions?: { id: string; title: string; open?: boolean; reply?: boolean | string; run?: string }[];
    /** (4.12.0) Arquivos do app: icon (redondo, ao lado do texto) e badge (silhueta da barra de status). Sem eles vai o ícone do app. */ icon?: string; badge?: string;
    /** (4.12.0) "#rrggbb". */ color?: string; /** (4.12.0) Não sai arrastando. */ ongoing?: boolean;
    group?: string; visibility?: 'private' | 'public' | 'secret'; silent?: boolean;
    image?: string; imageScope?: string; messages?: { from?: string; text: string; at?: number }[]; route?: string;
  } | string, body?: string): Promise<{ id: number }>;
  /**
   * (4.12.0) Atualização ao vivo (entrega, corrida, cronômetro). No Android 16+ pode ficar em destaque na barra de status e na tela bloqueada
   * (state.promoted diz se ficou); antes disso é uma notificação fixa. short cabe na barra ("12 min"). As atualizações podem vir à vontade: o
   * Quil junta o excesso e mostra a última (até 4 por segundo e 240 por minuto). [notificação fixa testada; o destaque, no Android 17]
   */
  live(o: { tag?: string; title: string; body?: string; short?: string; progress?: { value?: number; max?: number; indeterminate?: boolean };
    segments?: { length: number; color?: string }[]; points?: { position: number; color?: string }[]; tracker?: string; actions?: any[]; color?: string; icon?: string }):
    Promise<{ id: number; state: { promoted: boolean; reason?: string }; update(change: any): Promise<any>; end(last?: { title: string; body?: string }): Promise<any> }>;
  cancel(tag: string): Promise<any>;
  cancelAll(): Promise<any>;
  /** (4.12.0) Ações tocadas desde a última leitura; guardadas por app (com o app fechado e depois de reiniciar). [testado no emulador] */
  takeActions(): Promise<{ action: string; tag: string | null; id: number; at: number; route?: string; /** (4.12.0) O que a pessoa escreveu numa ação com reply. */ text?: string }[]>;
  /** (4.12.0) fn para cada ação tocada: ao registrar e sempre que o app volta à tela. Devolve a função que cancela. */
  onAction(fn: (a: { action: string; tag: string | null; id: number; at: number; route?: string }) => void): () => void;
  /** (4.12.0) Categorias do app no Android e se estão silenciadas. */
  channels(): Promise<{ enabled: boolean; channels: { category: string; label: string; created: boolean; muted: boolean }[] }>;
}

type ScheduleEvent = 'charging' | 'internet' | 'unmetered' | 'bluetooth' | 'boot';
interface QuilScheduler {
  /**
   * Com o app fechado: notificação e script (JavaScript isolado, ou Python/Node nativos com script.engine — 4.4.0). A
   * opção antiga `termux:` (comando no app Termux) é recusada com bad_args. Permissão: schedule (+ notifications),
   * todas como "Permitir sempre" (senão: permission_not_permanent). repeat mínimo 15 min; 50 por app; condições não atendidas adiam 15 min;
   * recriado após reinício. Hora: no minuto certo se o usuário ligou "Alarmes e lembretes exatos" para o Quil (medido: 18 ms, até em repouso
   * profundo); sem isso o Android escolhe o momento (medido: ~2 min depois). [testado]
   * (4.12.0) when: no lugar da hora, um acontecimento, com o app fechado: 'charging' (entrou na tomada), 'internet', 'unmetered' (rede sem
   * cobrança, em geral Wi-Fi), 'bluetooth' (aparelho pareado conectou; device filtra por nome ou endereço) ou 'boot'. Dispara uma vez por
   * ocorrência; once: só a primeira; cooldownMs: intervalo mínimo (15 min).
   */
  set(id: string, o: { at?: number | Date; inMs?: number; when?: ScheduleEvent | { event: ScheduleEvent; device?: string; once?: boolean; cooldownMs?: number }; repeat?: number; notification?: { title: string; body?: string }; script?: { code: string; input?: any; fetch?: string[]; engine?: 'js' | 'python' | 'node' }; requireCharging?: boolean; requireNetwork?: boolean; requireUnmetered?: boolean }): Promise<{ id: string; at: number }>;
  /**
   * (3.5.0) Último resultado de um script agendado (ou null). engine 'js' (padrão): isolado, até 60 s; `input` é
   * {data, fetched: [{url, status, body, error}], previous, now}; devolver {notify:{title, body}} mostra uma notificação.
   * (4.4.0) engine 'python'/'node': motor nativo isolado (64 bits), até 3 min; INPUT = o mesmo objeto; módulo `quil`
   * para a pasta do app e HTTP SÓ com as permissões salvas como Permitir (senão permission_denied); result = JSON da
   * última linha impressa (com notify, idem); exitCode; falhas vão para Feedback e Erros. [testado com a tela fechada]
   */
  result(id: string): Promise<{ id: string; at: number; ok: boolean; result?: any; stdout?: string; stderr?: string; exitCode?: number; engine?: string; error?: { code: string; message: string } } | null>;
  cancel(id: string): Promise<boolean>;
  cancelAll(): Promise<any>;
  list(): Promise<any[]>;
  /** (4.12.0) Roda agora, como teste, sem mexer no horário marcado. [testado] */
  runNow(id: string): Promise<any>;
  /** (4.12.0) As últimas execuções: hora, origem (hora marcada, acontecimento, à mão), atraso e resultado. [testado] */
  history(id: string): Promise<{ at: number; planned?: number; delayMs?: number; delayReason?: string; cause: string; status: 'ok' | 'failed' | 'waiting'; why?: string; error?: string; ms?: number }[]>;
}

interface QuilBackground {
  /**
   * Permissão: background (notificação fixa com Parar). Chame com o app na tela.
   * {afterClose:true}: o usuário confirma e o app CONTINUA depois de fechado (voltar ou tirar dos recentes): página,
   * Linux e servidores seguem; reabrir devolve a mesma página. Acaba com Parar, revogação, atualização, remoção ou se
   * o Android encerrar o processo; não volta sozinho após reiniciar. Com o app fechado não há diálogos nem seletores
   * (erro unavailable_background). Exige as notificações do Quil ligadas. Erros: cancelled,
   * android_permission_denied. [testado]
   */
  keepAlive(enabled?: boolean, o?: { afterClose?: boolean }): Promise<boolean>;
}

interface QuilIpc {
  /** Os dois apps precisam da permissão ipc e estar abertos. fn({from:{id,manifestId,name}, data}) [testado] */
  listen(fn: (message: { from: { id: string; manifestId: string; name: string }; data: any }) => void): Promise<Stoppable>;
  peers(): Promise<{ id: string; manifestId: string; name: string }[]>;
  /** to = id ou manifestId. Até 256 KB. -> canais entregues. */
  send(to: string, data: any): Promise<number>;
}

/** Uma ferramenta que um app oferece (contrato de quil.exports.json) e o que o Quil sabe dela AGORA. */
interface NexusTool {
  id: string; version: string; title: string; description: string; runtime: 'js' | 'wasm' | 'python' | 'node' | 'shell';
  effects: string[]; network: boolean; timeoutMs: number; permissions: string[]; locality: 'device' | 'lan' | 'internet'; languages: string[];
  idempotent: boolean;
  /** Muda o que está fora da ferramenta (escrita, envio, compra...): o Quil nunca repete nem troca de provedor sozinho. */
  externalEffect: boolean;
  contractHash: string;
  cost: { kind: 'local' | 'network' | 'paid'; estimatedMs: number | null; memoryMb: number | null; notes: string };
  /** `idDoApp:idDaFerramenta` */
  ref: string;
  app: { id: string; manifestId: string; name: string; version: string };
  /** active = pode ser chamada; disabled = o usuário desligou; blocked = falta uma permissão do provedor (ou o runtime no aparelho); invalid = o pacote não cumpre o contrato. */
  status: 'active' | 'disabled' | 'blocked' | 'invalid';
  ready: boolean; reason: string | null;
  /** Só com schemas: true. */
  inputSchema?: any; outputSchema?: any;
  /** Este app já escolheu este provedor para esta ferramenta. */
  chosen?: boolean;
}

interface NexusResult<T = any> {
  output: T;
  provider: { id: string; manifestId: string; name: string; version: string };
  tool: { id: string; version: string; title: string };
  /** O id da chamada (o que foi passado em callId, ou um gerado). */
  callId: string; ms: number;
  /** persistent = escolha guardada; session = "só desta vez". */
  binding: 'persistent' | 'session';
}

interface NexusBinding { consumer: string; consumerName: string; tool: string; provider: string; providerName: string; contract: string; version: string; networkAccepted: boolean; at: number }

interface NexusCatalogChange { kind: 'installed' | 'updated' | 'removed' | 'revoked' | 'granted' | 'disabled' | 'enabled' | 'invalid' | 'changed'; appId: string; app: string; tool: string | null; detail: string }

interface QuilNexus {
  /**
   * Ferramentas dos OUTROS apps. Permissão nexus. {revision, generatedAt, tools}: revision muda quando o catálogo muda. [implementado]
   */
  list(o?: { tool?: string; onlyReady?: boolean; schemas?: boolean }): Promise<{ revision: string; generatedAt: number; tools: NexusTool[] }>;
  /** Uma ferramenta em detalhe: provedores (com esquemas e o que já foi medido) e a escolha atual. */
  inspect(tool: string, o?: { provider?: string }): Promise<{ tool: string; providers: (NexusTool & { measured: { calls: number; ok: number; p50Ms: number | null; p95Ms: number | null } })[]; binding: NexusBinding | null }>;
  /** Pergunta AGORA ao usuário qual app atende a ferramenta (mesmo com escolha guardada). Erro not_chosen se ele cancelar. */
  choose(tool: string, o?: { provider?: string }): Promise<{ provider: { id: string; name: string; version: string }; tool: { id: string; version: string }; binding: string; remembered: boolean; networkAccepted: boolean }>;
  /**
   * Executa a ferramenta de outro app. Com mais de um provedor ativo o Quil pergunta ao usuário (nunca escolhe sozinho). `files`: campo do
   * inputSchema -> handle de Quil.files.pick, ou {path} de um arquivo da pasta privada deste app (o provedor lê só durante a chamada). Nunca repete a chamada nem troca de provedor.
   * Erros: no_provider, provider_unavailable, not_chosen, bad_input, bad_output, network_blocked, cycle, depth_exceeded, busy, rate_limited, timeout,
   * revoked, provider_gone, contract_changed, cancelled, tool_failed, permission_denied.
   */
  invoke<T = any>(tool: string, input?: any, o?: {
    provider?: string; files?: Record<string, string | { handle: string } | { path: string; scope?: 'private' }>; timeoutMs?: number; signal?: AbortSignal; callId?: string;
    onProgress?: (p: { fraction: number; text: string }) => void;
  }): Promise<NexusResult<T>>;
  /** Interrompe uma chamada em andamento (o AbortSignal de invoke faz o mesmo). */
  cancel(callId: string): Promise<boolean>;
  /** As escolhas guardadas deste app. */
  bindings(): Promise<NexusBinding[]>;
  /** Desfaz a escolha: a próxima chamada pergunta de novo. */
  unbind(tool: string): Promise<boolean>;
  /** Chamadas deste app (o histórico sobrevive à atualização do provedor). */
  history(o?: { tool?: string; provider?: string; limit?: number }): Promise<{ id: string; at: number; tool: string; provider: string; providerName: string; version: string; ok: boolean; code: string; ms: number }[]>;
  /** fn({revision, changes}) a cada mudança do catálogo (instalação, atualização, revogação, desligamento, remoção). */
  watch(fn: (e: { revision: string; generatedAt: number; changes: NexusCatalogChange[] }) => void): Promise<Stoppable & { revision: string }>;
  /** O que ESTE app oferece, como o Quil leu do pacote (sem permissão): status e problemas de cada ferramenta. */
  exports(): Promise<{ declares: boolean; enabled: boolean; tools: NexusTool[]; problems: string[]; revision: string }>;
}

// ====================================================================== hardware

interface BleDevice { address: string; name: string | null; type: string; bonded: boolean; rssi?: number; transport?: string; services?: string[]; manufacturerData?: Record<string, string>; }

interface BleConnection extends Emitter {
  sid: string; device: BleDevice; services: { uuid: string; characteristics: { uuid: string; properties: string[] }[] }[];
  /** on('notify', {service, characteristic, data}), on('disconnect') */
  read(service: string, characteristic: string): Promise<Uint8Array>;
  write(service: string, characteristic: string, data: Bytes, o?: { withResponse?: boolean; chunk?: number }): Promise<any>;
  subscribe(service: string, characteristic: string, fn: (data: Uint8Array) => void): Promise<any>;
  unsubscribe(service: string, characteristic: string): Promise<any>;
  requestMtu(mtu: number): Promise<number>;
  rssi(): Promise<number>;
  disconnect(): Promise<any>;
}

interface ByteChannel extends Emitter { sid: string; write(data: Bytes): Promise<any>; close(): Promise<any>; }

interface QuilBluetooth {
  status(): Promise<{ supported: boolean; enabled: boolean; le: boolean }>;
  /** Permissão: bluetooth (todas abaixo). [busca testada no emulador; conexão não validada] */
  enable(): Promise<boolean>;
  paired(): Promise<BleDevice[]>;
  scan(o: { mode?: 'le' | 'classic' | 'both'; service?: string; timeout?: number }, fn: (d: BleDevice) => void): Promise<{ sid: string; done: Promise<void>; stop(): Promise<any> }>;
  connect(address: string, o?: { autoConnect?: boolean; timeout?: number }): Promise<BleConnection>;
  openSerial(address: string, o?: { uuid?: string; insecure?: boolean }): Promise<ByteChannel>;
}

interface UsbDeviceInfo { name: string; vendorId: number; productId: number; class: number; manufacturer: string | null; product: string | null; serialNumber: string | null; hasPermission: boolean; interfaces: any[]; serialDriver: 'cdc' | 'ftdi' | 'cp210x' | 'ch34x' | null; }
interface UsbHandle {
  sid: string;
  claim(interfaceIndex: number): Promise<any>;
  controlTransfer(o: { requestType: number; request: number; value?: number; index?: number; data?: Bytes; length?: number; timeout?: number }): Promise<{ bytes: number; data?: Uint8Array }>;
  transferIn(endpoint: number, length?: number, timeout?: number): Promise<Uint8Array>;
  transferOut(endpoint: number, data: Bytes, timeout?: number): Promise<{ bytes: number }>;
  close(): Promise<any>;
}

interface QuilUsb {
  /** USB host/OTG. Permissão: usb + autorização do Android por aparelho. [não validado] */
  list(): Promise<UsbDeviceInfo[]>;
  watch(fn: (event: 'attached' | 'detached', device: any) => void): Promise<Stoppable>;
  requestPermission(name: string): Promise<boolean>;
  open(name: string): Promise<UsbHandle>;
}

interface SerialChannel extends ByteChannel {
  driver: string;
  setSignals(s: { dtr?: boolean; rts?: boolean }): Promise<any>;
  onLine(fn: (line: string) => void): SerialChannel;
}

interface ModbusMaster {
  readCoils(unit: number, address: number, count: number): Promise<boolean[]>;
  readDiscreteInputs(unit: number, address: number, count: number): Promise<boolean[]>;
  readHoldingRegisters(unit: number, address: number, count: number): Promise<number[]>;
  readInputRegisters(unit: number, address: number, count: number): Promise<number[]>;
  writeSingleCoil(unit: number, address: number, on: boolean): Promise<any>;
  writeSingleRegister(unit: number, address: number, value: number): Promise<any>;
  writeMultipleRegisters(unit: number, address: number, values: number[]): Promise<any>;
}

interface QuilSerial {
  /** Adaptadores CDC-ACM, FTDI, CP210x, CH34x. Permissão: usb. [não validado em hardware] */
  list(): Promise<UsbDeviceInfo[]>;
  open(name: string, o?: { baudRate?: number; dataBits?: 5 | 6 | 7 | 8; stopBits?: '1' | '1.5' | '2'; parity?: 'none' | 'odd' | 'even' | 'mark' | 'space'; dtr?: boolean; rts?: boolean; driver?: string; port?: number }): Promise<SerialChannel>;
  /** Mestre Modbus RTU sobre um canal serial (USB ou Bluetooth). Síncrona. */
  modbus(port: ByteChannel, o?: { timeout?: number }): ModbusMaster;
  /** CRC-16/MODBUS. Síncrona. */
  crc16(data: Uint8Array): number;
}

interface NfcTag { id: string; techs: string[]; ndefType?: string; maxSize?: number; writable?: boolean; formatable?: boolean; records: { tnf: number; type: string; payload: string; uri?: string; mime?: string; text?: string; lang?: string }[]; }

interface QuilNfc {
  status(): Promise<{ supported: boolean; enabled: boolean }>;
  /** Permissão: nfc; só com o app na tela. [não validado] */
  read(fn: (tag: NfcTag) => void): Promise<Stoppable>;
  write(records: { text?: string; lang?: string; uri?: string; mime?: string; externalType?: string; domain?: string; payload?: string }[], o?: { timeout?: number }): Promise<{ id: string; bytes: number }>;
}

interface MidiPort extends Emitter {
  sid: string; device: any; canSend: boolean; canReceive: boolean;
  /** on('message', (bytes: Uint8Array, timestampMs: number)) */
  send(bytes: number[] | Uint8Array, delayMs?: number): Promise<any>;
  noteOn(note: number, velocity?: number, channel?: number): Promise<any>;
  noteOff(note: number, channel?: number): Promise<any>;
  control(controller: number, value: number, channel?: number): Promise<any>;
  program(program: number, channel?: number): Promise<any>;
  close(): Promise<any>;
}

interface QuilMidi {
  /** Permissão: midi. [testado com instrumento virtual; hardware não validado] */
  list(): Promise<{ id: number; name: string; manufacturer: string; type: string; inputs: number; outputs: number; ports: any[] }[]>;
  watch(fn: (event: 'added' | 'removed', device: any) => void): Promise<Stoppable>;
  open(target: number | { bluetooth: string }, o?: { toPort?: number; fromPort?: number }): Promise<MidiPort>;
}

interface EscPosBuilder {
  init(): EscPosBuilder; text(s: string): EscPosBuilder; line(s?: string): EscPosBuilder; feed(n?: number): EscPosBuilder;
  align(a: 'left' | 'center' | 'right'): EscPosBuilder; bold(on?: boolean): EscPosBuilder; underline(on?: boolean): EscPosBuilder;
  size(width?: number, height?: number): EscPosBuilder; cut(): EscPosBuilder; drawer(): EscPosBuilder;
  barcode(data: string, height?: number): EscPosBuilder; qr(data: string, size?: number): EscPosBuilder;
  image(canvasOrImageData: any): EscPosBuilder; raw(bytes: number[]): EscPosBuilder; bytes(): Uint8Array;
}

interface QuilEscpos {
  /** Comandos de impressora térmica (CP850). Envie bytes() por bluetooth/usb/tcp. [não validado em impressora] Síncrona. */
  builder(o?: { codepage?: number }): EscPosBuilder;
}

interface QuilStream {
  /** Fecha qualquer canal pelo sid. */
  close(sid: string): Promise<boolean>;
}

// ====================================================================== GNSS (V5 §22)
interface GnssSatellite { svid: number; constellation: 'GPS' | 'GLONASS' | 'Galileo' | 'BeiDou' | 'QZSS' | 'SBAS' | 'NavIC' | 'desconhecida';
  cn0DbHz: number; elevation: number; azimuth: number; usedInFix: boolean; almanac: boolean; ephemeris: boolean; carrierHz: number | null }
interface GnssStatusInfo { inView: number; usedInFix: number; byConstellation: Record<string, number>; satellites: GnssSatellite[] }
interface QuilGnss {
  /**
   * O que o Android informa do receptor (sem permissão). capabilities só no Android 12+; measurementCorrections e
   * satelliteBlocklist só existem no Android 14+ (no 12 e no 13 vêm null: desconhecido, não false). [testado no emulador API 37; medir no aparelho]
   */
  info(): Promise<{ hasGps: boolean; hardwareModel: string | null; hardwareYear: number | null;
    capabilities: { measurements: boolean; navigationMessages: boolean; measurementCorrections: boolean | null; antennaInfo: boolean; satelliteBlocklist: boolean | null } | null; note: string }>;
  /**
   * Receptor ao vivo: mantém o GPS ligado enquanto aberto (gasta bateria). Permissão location + localização PRECISA do
   * Android. onMeasurements só se o chip oferecer (resolve measurements:false quando não). Erros: unsupported (sem GPS),
   * location_disabled, android_permission_denied. Nada é estimado: campos que o chip não dá vêm null. [implementado; medir no aparelho]
   */
  watch(handlers: { onStatus?: (s: GnssStatusInfo) => void; onLocation?: (p: any) => void; onFirstFix?: (d: { ttffMs: number }) => void;
    onNmea?: (d: { message: string; timestamp: number }) => void; onMeasurements?: (d: { clock: any; measurements: any[] }) => void;
    onMeasurementsStatus?: (d: { status: 'ready' | 'not_supported' | 'location_disabled' | 'not_allowed' | 'unknown' }) => void },
    o?: { nmea?: boolean; measurements?: boolean; interval?: number }): Promise<{ sid: string; measurements: boolean | null; stop(): Promise<void> }>;
}


// ====================================================================== contas conectadas (V5 §32–35)

interface QuilAccount { id: string; provider: string; email: string | null; name: string | null; scopes: string[]; grantedScopes: string[]; createdAt: number; kind: 'oauth' | 'google-play'; }
interface QuilAccountResponse { status: number; ok: boolean; headers: Record<string, string>; contentType: string | null; json(): Promise<any>; text(): Promise<string>; bytes(): Promise<Uint8Array>; blob(): Promise<Blob>; }
type AccountRef = string | QuilAccount;
interface QuilAccounts {
  /** Provedores cadastrados (sem segredos), estado do Google do aparelho e o endereço de retorno OAuth. */
  providers(): Promise<{ providers: { id: string; name: string; oidc: boolean; scopes: string[]; apiHosts: string[] }[]; google: { playServices: boolean; scopes: string[] }; redirectUri: string }>;
  /** Só as contas que ESTE app conectou (cada conta pertence a um app: login, tokens e escopos próprios). [testado] */
  list(): Promise<QuilAccount[]>;
  /** Seletor de contas do Android: devolve só a conta que o usuário escolher. */
  chooseDevice(o?: { types?: string[] }): Promise<{ name: string; type: string }>;
  /** Propõe um provedor OAuth 2.0/OIDC (o usuário confirma). issuer = descoberta OIDC. client_id vem do cadastro do app no provedor. Permissão: network.internet. [testado] */
  addProvider(o: { id: string; name?: string; issuer?: string; authorizationEndpoint?: string; tokenEndpoint?: string; revocationEndpoint?: string; userinfoEndpoint?: string; jwksUri?: string; clientId: string; scopes?: string[]; apiHosts: string[]; allowHttpLocal?: boolean }): Promise<{ id: string; oidc: boolean }>;
  /** Conecta PARA ESTE APP pelo navegador do sistema (PKCE S256, state, nonce; id_token conferido), ou reutiliza uma conta do próprio app (account = id); o usuário confirma. provider 'google' = conta do aparelho pelo Play services. Erros: rejected, not_registered, cancelled, permission_denied, reauth. [testado com OIDC local; Google não testado] */
  connect(o: { provider: string; scopes?: string[]; account?: string; loginHint?: string }): Promise<QuilAccount>;
  /** Chamada com o token injetado pelo Quil, só nos hosts da conta. O token nunca chega ao app. [testado] */
  fetch(account: AccountRef, url: string, init?: { method?: string; headers?: Record<string, string>; body?: any }): Promise<QuilAccountResponse>;
  /** Este app abre mão da conta (revoga e apaga, sem confirmação). */
  release(account: AccountRef): Promise<{ released: boolean }>;
  /** Desconecta e revoga no provedor (o usuário confirma). [testado] */
  disconnect(account: AccountRef): Promise<{ disconnected: boolean; revokedAtProvider: boolean; note: string | null }>;
}
interface DriveFile { id: string; name: string; mimeType: string; size?: string; modifiedTime: string; createdTime: string; parents?: string[]; trashed?: boolean; webViewLink?: string; md5Checksum?: string; owners?: { displayName: string; emailAddress: string }[]; }
interface QuilGoogle {
  /** Google Drive v3 sobre Quil.accounts.fetch (escopo mínimo: 'drive.file'). [não verificado com o Google] */
  drive: {
    list(account: AccountRef, o?: { q?: string; pageSize?: number; pageToken?: string; orderBy?: string; fields?: string; spaces?: string }): Promise<{ files: DriveFile[]; nextPageToken?: string }>;
    folder(account: AccountRef, folderId?: string, o?: { pageToken?: string }): Promise<{ files: DriveFile[]; nextPageToken?: string }>;
    search(account: AccountRef, text: string, o?: object): Promise<{ files: DriveFile[]; nextPageToken?: string }>;
    get(account: AccountRef, id: string, fields?: string): Promise<DriveFile>;
    download(account: AccountRef, id: string): Promise<Uint8Array>;
    exportAs(account: AccountRef, id: string, mime: string): Promise<Uint8Array>;
    createFolder(account: AccountRef, name: string, parentId?: string): Promise<DriveFile>;
    upload(account: AccountRef, name: string, data: string | Blob | ArrayBufferView | ArrayBuffer, o?: { mimeType?: string; parentId?: string }): Promise<DriveFile>;
    rename(account: AccountRef, id: string, name: string): Promise<DriveFile>;
    trash(account: AccountRef, id: string): Promise<{ id: string; trashed: boolean }>;
    about(account: AccountRef): Promise<{ user: any; storageQuota: { limit?: string; usage: string; usageInDrive: string; usageInDriveTrash: string } }>;
  };
  /** Gmail v1 (escopos 'gmail.readonly' / 'gmail.send'). [não verificado com o Google] */
  gmail: {
    profile(account: AccountRef): Promise<{ emailAddress: string; messagesTotal: number; threadsTotal: number; historyId: string }>;
    list(account: AccountRef, o?: { q?: string; maxResults?: number; pageToken?: string; labelIds?: string }): Promise<{ messages?: { id: string; threadId: string }[]; nextPageToken?: string }>;
    get(account: AccountRef, id: string, format?: 'metadata' | 'full' | 'minimal'): Promise<any>;
    send(account: AccountRef, o: { to: string; subject?: string; text?: string }): Promise<any>;
  };
}
```
