# Interoperabilidade: o que os outros fazem e o que o Quil decidiu (M-F07)

Consulta em 22/12/2026, nas páginas citadas. "Não informado" quer dizer que a página lida não diz.

## Comparação

| Projeto | Licença | Formato do app | Ponte com o aparelho | Gera APK? | Custo |
| --- | --- | --- | --- | --- | --- |
| [iappyxOS](https://github.com/iappyx/iappyxOS) | MIT | HTML/JS dentro de um APK-casca | `window.iappyx`, 37 classes e mais de 140 métodos (número do próprio projeto) | Sim, assinado no aparelho | Grátis; exige instalar cada APK |
| [iappyxOS Launcher](https://github.com/iappyx/iappyxOS-Launcher) | MIT | Um HTML por widget | A mesma, em WebView isolado | Não para o widget | Grátis |
| [Dweb Browser](https://github.com/BioforestChain/dweb_browser) | [MIT](https://github.com/BioforestChain/dweb_browser/blob/main/LICENSE) | Web app com arquivo de configuração próprio, empacotado por `@plaoc/cli` | Módulos com nome (`file.std.dweb`, `haptics.sys.dweb`, `js.browser.dweb`) | Não | Grátis |
| [SoifGo](https://b4x.com/android/forum/threads/soifgo-a-free-android-app-built-with-b4a.172370/) | Não confirmada: um índice de busca diz MIT, a página lida não | HTML colado na tela | WebView com Bluetooth, MQTT e sensores; nomes não informados | Não informado | Grátis |
| [DroidScript](https://droidscript.org) | Do núcleo: não informada | Projeto JS ou Python próprio | Objeto `app`; plugins por SDK Java | Oferece compilação | Grátis, com plugins pagos |
| [MiniApp do W3C](https://www.w3.org/TR/miniapp-manifest/) | Documento do W3C | ZIP com `manifest.json`, `app.js`, `app.css`, `pages/` | Depende do motor | Não | Descontinuado em 11/08/2026 |

## Decisões

| Ideia | Decisão | Motivo |
| --- | --- | --- |
| Manifesto web (PWA) | **Feito**: nome, ícone, página inicial, atalhos e compartilhar | Existe em sites reais e não obriga nada do autor |
| Manifesto MiniApp | **Feito só como metadado**: id, versão, primeira página, tela cheia e permissões conhecidas | O padrão foi descontinuado; escrever um motor de `App()`/`Page()` seria manter um formato morto |
| Serviços com nome entre apps (Dweb) | **Já existe** no Quil Nexus, com contrato, consentimento e revogação | Não precisa de outro registro |
| Empacotar cada app em APK (iappyxOS) | **Recusado** | O pedido do projeto é não exigir APK de app; e cada APK pediria instalação e permissões próprias |
| Widget em HTML (iappyxOS Launcher) | **Já existe**, com limites do Android descritos na skill | Mesma ideia, sem código copiado |
| Traduzir `window.iappyx` para `Quil` | **Não feito** | A licença deixa; faltam apps reais para testar, e tradução sem prova prometeria o que não foi medido |
| Código do DroidScript ou do SoifGo | **Não usar** | Licença não confirmada na fonte |

Nenhuma linha de código desses projetos entrou no Quil. Custo das decisões feitas: cerca de 25 linhas no conversor `WebManifest.kt`, sem dependência nova.

## Como estender o Quil sem copiar código

1. Um site comum entra como está. Sem manifesto, o Quil cria nome, id e ícone.
2. Uma biblioteca JavaScript vai dentro do pacote do app, com a licença dela junto.
3. Uma linguagem nova ou um motor novo é um app: declare `languages` ou `engines` no manifesto (ver `linguagem-ipe.html` e `dois-motores.html` na skill).
4. Uma função para outros apps é uma ferramenta do Quil Nexus.
5. Só copie código de fora com licença que permita, confirmada no repositório do autor. Ideia e comportamento podem ser refeitos; texto e código, não.

## Evidência

- App mínimo sem metadados: `ImportAnythingFormatsTest` e a suíte de importação no emulador.
- Pacote rico: `NexusTest` e os 25 apps de `exemplos/referencia-v5`.
- Manifesto web e MiniApp convertidos: `BackgroundAndIntegrationTest`. O que não tem equivalente aparece na tela de importação.
