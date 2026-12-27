# Feedback e Erros (`Quil.feedback`, `Quil.errors`, `Quil.logs.write`, `Quil.diagnostics`) — desde 4.4.0

O Quil tem uma central **Feedback e Erros**, local (nada sai do aparelho). Ela recebe sozinha:
- erros não tratados da página (`window.onerror`, `unhandledrejection`), com rastro, arquivo e linha;
- falhas de chamadas do SDK (`Quil.fs.readText` de arquivo inexistente etc.);
- falhas do Python e do Node nativos (código de saída diferente de zero);
- quedas da página (processo do WebView morto) e falhas do próprio Quil.

Também entram `console.log/info/debug/warn/error` (logs com cota própria) e os agendamentos Python/Node que falharem.
Erros iguais viram um registro com contagem. Senhas, tokens, chaves e JWT são mascarados antes de gravar. O usuário vê
tudo em **⋮ > Feedback e Erros** ou em **Detalhes do app** (abas Visão geral, Erros, Logs, Feedbacks, Correções e
Notas da IA; filtros por app, gravidade, versão, sugestões e texto; exportação JSON; análise "causa confirmada /
provável / hipótese"), e pode gerar um pacote `.quilrepair` ("Preparar atualização com IA") com o código (e as versões
anteriores, se quiser), os erros, os feedbacks, as notas e as capacidades, para outra IA corrigir o app.

O Quil também oferece feedback **sem depender do app**: em Detalhes ("Contar um problema ou sugerir algo"), na tela
de falha ("Contar o que aconteceu") e num aviso discreto no primeiro erro de cada abertura ("Contar"). O formulário do
Quil pode anexar uma captura da tela do app — só se o usuário marcar.

## Contrato para apps gerados por IA (obrigatório)
1. **Botão de feedback** visível (menu, rodapé ou `Quil.feedback.button()`), que chame `Quil.feedback.open()`.
2. **Erros tratados registrados**: em todo `catch` que esconde um erro do usuário, `Quil.errors.report(e, {code})`.
3. **Notas de desenvolvimento** desta versão: `quil.development.json` no pacote `.quil` (ou um
   `<script type="application/quil-dev+json">` no HTML). Campos: `appVersion`, `changes`, `pending`, `limitations`,
   `testsDone`, `testsNotDone`, `fixedIssues` (ids de registros da central que esta versão corrige). Aqui, `limitations` é o que o SEU APP não faz.
   O que o QUIL não permite vai em outra lista, `quil.limitations.json` (ou `<script type="application/quil-limitations+json">`): misturar as duas
   faz o usuário ter de separar, uma a uma, o que é limite do app e o que é do Quil.
4. Nunca coloque dados pessoais, senhas ou tokens em `context`, `data` ou mensagens.

```js
// botão pronto (canto inferior direito) ou o seu próprio
Quil.feedback.button({ prefill: { screen: 'inicio' } });
document.querySelector('#feedback').onclick = () => Quil.feedback.open({ type: 'suggestion', screen: telaAtual });

// sem formulário do Quil (a tela é do app)
await Quil.feedback.send({ type: 'bug', title: 'Total errado', description: texto, rating: 2, steps, expected, observed });

try { await salvar(); } catch (e) { Quil.errors.report(e, { code: 'salvar', operationId: pedido.id }); mostrarAviso(); }
await Quil.errors.capture(() => importar(arquivo), { code: 'importar' });   // registra e repassa

Quil.logs.warn('cache quase cheio', { usadoMb: 95 });   // persiste (120 por minuto por app)
const meus = await Quil.diagnostics.list({ categories: ['error'], states: ['new', 'reopened'] });
const resumo = await Quil.diagnostics.summary();       // {critical, openErrors, pendingFeedback, total, recurrent, pendingSuggestions, fixed}
const quedas = await Quil.crashes.list();               // = diagnostics.list({categories: ['crash', 'webview']})
const notas = await Quil.developerNotes.list();         // = diagnostics.notes()
```

```html
<script type="application/quil-dev+json">
{ "appVersion": "1.3.0",
  "changes": ["corrige o total com desconto", "exporta CSV"],
  "pending": ["modo escuro"], "limitations": ["sem impressão"],
  "testsDone": ["total com 0, 1 e 50 itens"], "testsNotDone": ["aparelho físico"],
  "fixedIssues": [12, 15] }
</script>
```

## Estados de um registro
`new` → `analyzing` → `confirmed` → `planned` → `fix_proposed` → `fixed_by_developer` → `awaiting_validation` →
`validated` (e `reopened`, `archived`). Só o usuário marca `validated`. `fixedIssues` nas notas marca
`fixed_by_developer` ("corrigido segundo o desenvolvedor"); o mesmo erro de novo reabre (`reopened`).

## Limites
Feedback: 30 por hora por app. Logs e erros: 120 por minuto por app; 3000 registros por app (some primeiro o que é
log, arquivado ou validado; feedback fica). `context`/`data`: até 8 KB. `Quil.feedback.open` precisa da tela do app
(não na janela flutuante). Remover o app apaga os registros dele. Erros de scripts de outra origem (CDN sem
`crossorigin`) chegam sem rastro: o navegador esconde os detalhes; o Quil registra a mensagem pelo console.
