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
