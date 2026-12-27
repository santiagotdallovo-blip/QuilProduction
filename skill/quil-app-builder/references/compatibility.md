# Compatibilidade

<!-- gerado:inicio edicao -->
| Item | Valor |
|---|---|
| Android mínimo | 8.0 (API 26) |
| Processadores | arm64-v8a, armeabi-v7a, x86_64, x86, num único APK |
| targetSdk do Quil | 36 |
| WebView | 101 ou mais novo; abaixo disso o Quil abre o app no GeckoView (menos em x86 de 32 bits) |
| SDK | 4.13.0 (`Quil.version`) |
| APK | 4.13.0 (versionCode 65) |
<!-- gerado:fim edicao -->

**V5:** o app Termux nunca é usado; Linux nativo só com o Modo de código confiável; modo offline estrito por
processo selado (x86 de 32 bits sem o modo); bloqueio de tela pela acessibilidade (Android 9+) mantém a digital.

**O que foi testado (4.13.0):** Android 17 (emulador x86_64, suíte completa); Android 12, 13 e 14 (x86_64, com o WebView 91 a 113 de cada imagem);
Android 15 com páginas de memória de 16 KB (as partes que dependem disso); Android TV 16 (x86_64, todas as telas só com controle remoto);
formato de tablet; e Android 8.0 (x86 de 32 bits: ficha do aparelho, Linux do Quil, IA e voz; as páginas não abrem ali até o WebView ser
atualizado). Aparelhos físicos e ARM **não foram testados** (sem aparelho físico por decisão do proprietário).

## Dois motores de página (4.13.0)
A pessoa escolhe, em Detalhes do app, entre o WebView do Android (padrão) e o **GeckoView** (motor do Firefox, dentro do Quil). Num aparelho com
WebView antigo demais, o Quil abre o app no GeckoView sozinho. O seu app não escolhe nem é avisado: escreva para os dois.
- `Quil.*`, permissões, rede, arquivos, câmera, download, controles e armazenamento funcionam nos dois. Trocar de motor leva IndexedDB e
  localStorage; cookies de login podem se perder: trate "sessão expirada".
- A origem muda (`https://<id>.invalid` no WebView, `http://<id>.localhost` no GeckoView): use caminhos relativos ou `location.origin`, nunca a
  origem escrita no código. As duas são contexto seguro.
- Detecte a função, não o navegador (`'gpu' in navigator`, `CSS.supports(...)`). Prefixos `-webkit-` precisam da forma padrão ao lado.
- Só no WebView: modo sem rede estrito, janelas flutuantes de página e receber uma pasta inteira por `webkitdirectory`
  (use `Quil.files.pickFolder()`, que vale nos dois). Não existe GeckoView em x86 de 32 bits.

## Por versão do Android
- Android 8 e 9 (API 26 a 28):
  - processos isolados são vagas fixas: no máximo 4 comandos `Quil.shell`, 2 modelos ONNX, 2 modelos de linguagem e
    2 sessões de GPU ao mesmo tempo no aparelho inteiro (`busy` além disso);
  - salvar em Downloads ou na galeria pede a permissão de armazenamento do Android;
  - estado térmico: `unsupported` / `"unknown"`;
  - `Quil.auth.confirm` usa a tela de bloqueio do aparelho.
- Processadores de 32 bits: `Quil.llm` só com modelos de até 1 GB; sem Python nativo (`Quil.python.engines()`);
  o Linux interno depende da memória do aparelho.
- Bibliotecas de outra arquitetura por tradutor (`Quil.capabilities().translated`, ex.: instalação forçada como ARM num
  x86): `Quil.models` (ONNX) responde `unsupported`.
- Android 11+: `storage.all` (acesso a todos os arquivos); `location.get` usa os provedores ligados.
- Android 12+: Bluetooth usa as permissões novas (no 10/11 a busca exige localização).
- Android 13+: notificações pedem permissão própria.
- Android 12+: o sistema pode encerrar processos em segundo plano do Linux nativo ("phantom processes").
- `Quil.customization` (4.5.1): paleta do Material You e `dynamicColors` só no Android 12+; cores do papel de parede
  (`wallpaper`) no 8.1+; no 8.0, `source: 'default'` (cores padrão do Quil). `contrast` só no 14+.
- `Quil.lockscreen.lock` (4.5.1): precisa de administradores de aparelho; TVs e alguns aparelhos não têm
  (`canLock: false`, erro `unsupported`).
- Termux interno em kernel antigo (< 4.8, comum em Android 8/9): mais lento e com falhas raras do proot.

## Compatibilidade com apps V1/V2
Todas as APIs V2 continuam iguais. Mudanças de comportamento da V3:
- `localhost` agora é permitido para apps que **declaram** `network.loopback` (o usuário ainda decide). Sem declarar,
  continua bloqueado e sem pergunta, como antes.
- Revogar permissão fecha canais na hora (antes: só no próximo uso).
- O limite de canais passou a 64.

## Como degradar com elegância
```js
const caps = window.Quil ? await Quil.capabilities().catch(() => null) : null;
const has = (ns) => caps && caps.modules.some(m => m.namespace === ns);
if (!has('bluetooth')) hideBluetoothUi('Este Quil não tem o módulo Bluetooth: atualize o app.');
const hw = (await Quil.device.capabilities()).hardware;   // {nfc, bluetoothLe, usbHost, midi, camera, gps...}
const linux = await Quil.termux.status();                 // {backend, trustedMode, quilPermission, internal}
```
Erros de indisponibilidade têm código claro: `unsupported`, `unavailable`, `sensor_unavailable`, `bluetooth_off`,
`nfc_off`, `trusted_mode_off`, `location_disabled` (veja [errors.md](errors.md)).
