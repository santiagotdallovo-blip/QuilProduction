# `.quilpatch` — correção pequena de um app instalado (V5 H13)

Status: **testado no emulador** (Quil 4.12.0). Formato `quilpatch/1`. Gerador: `scripts/make-quilpatch.mjs`.

## Quando usar

- O app já está instalado e a correção mexe em poucas linhas ou poucos arquivos.
- Você tem a **versão exata instalada** (o `.quilrepair` do app traz o código dela).
- Para mudança grande, troca de assinatura, troca de id ou primeira instalação, entregue o pacote inteiro (`.quil`).

## Como gerar

```sh
# 1. copie o app instalado para antes/ e faça a correção em depois/
# 2. aumente "version" no manifesto de depois/ (quil.json ou o bloco quil+json do index.html)
node scripts/make-quilpatch.mjs antes depois -o correcao.quilpatch --description "corrige a soma"
#    --migration  se a nova versão muda o formato dos dados (o Quil exige cópia dos dados para o Desfazer)
```

O script compara as duas versões, gera os trechos por linha, aplica o próprio patch e confere byte a byte que o resultado
é `depois/` antes de gravar. Recusa: id diferente, versão igual, nada mudou, sem manifesto.

## O que o Quil faz ao aplicar (Detalhes → Correção → Aplicar correção…)

1. **Prévia**: mostra arquivo a arquivo o que muda (`+`/`−`) ou, se não servir, o motivo. Nada é gravado.
2. **Confere a base**: id do manifesto, `fromVersion` = versão instalada, hash SHA-256 de cada arquivo tocado e cada linha
   de `remove`. Qualquer diferença → "base divergente" ou "conflito em X, linha N", e nada muda.
3. **Monta o resultado** e o passa pelas mesmas conferências de uma importação (manifesto, dependências, requisitos).
   A versão do manifesto resultante tem de ser `toVersion`. App assinado continua exigindo a mesma assinatura: o patch
   não serve para app assinado cuja assinatura o resultado perderia — entregue a versão assinada inteira.
4. **Troca transacional** (a mesma da atualização): cópia do código e dos dados antes, diário de troca em disco; se o
   processo morrer no meio, o Quil confirma ou desfaz a troca ao abrir.
5. **Desfazer** (continua disponível depois de sair e voltar, enquanto o app estiver na versão do patch): volta o código
   da cópia feita antes. Os dados atuais **continuam** — o que o usuário gravou depois do patch não se perde. Só com
   `"migration": true` os dados também voltam ao que eram antes do patch (a versão anterior não lê o formato novo); a tela
   avisa que o gravado depois se perde e pede confirmação.
6. Permissões novas que o resultado declarar não são concedidas: ficam "perguntar ao usar".

## Formato

Um zip com `quilpatch.json` e, para cada `put`, o arquivo em `files/<caminho>`:

```json
{ "format": "quilpatch/1",
  "app": { "id": "com.exemplo.copos", "fromVersion": "1.0.0", "toVersion": "1.0.1" },
  "description": "corrige a soma",
  "operations": [
    { "op": "edit", "path": "js/app.js", "sha256": "<hash do arquivo instalado>", "result": "<hash depois>",
      "hunks": [ { "at": 2, "remove": ["function somar(n) { total = total - n; }"],
                           "add":    ["function somar(n) { total = total + n; }"] } ] },
    { "op": "put", "path": "icone.png", "sha256": "<hash atual, ou null se o arquivo é novo>", "result": "<hash do novo>" },
    { "op": "delete", "path": "js/velho.js", "sha256": "<hash atual>" } ],
  "data": { "migration": false } }
```

- `at`: linha (1 = primeira) do arquivo **original**; os trechos não podem se sobrepor; inserir no fim = `at` igual ao
  número de linhas + 1 (o texto é dividido em `\n`; um `\n` final gera uma linha vazia no fim).
- `edit` só para texto UTF-8 até 8 MB; binário vai como `put`.
- Caminhos relativos, sem `..`, sem `/` inicial, cada caminho em uma só operação.
- Limites: 50 MB, 2000 operações, 5000 trechos.
- App de arquivo único: só `index.html` pode mudar (o bloco `quil+json` leva a nova versão).

## Erros (código da exceção)

| Código | Quando |
|---|---|
| `base_mismatch` | id, versão ou hash da base diferentes; conflito de linha; resultado mudou o id |
| `version_mismatch` | manifesto do resultado não diz `toVersion` |
| `signed` | app assinado e o resultado perderia a assinatura |
| `incompatible` | o resultado não passa nos requisitos do aparelho |
| `data_too_large` / `no_data_snapshot` | `migration: true` e os dados não cabem na cópia de segurança |
| `invalid` / `too_large` / `unsupported` | arquivo malformado, grande demais ou formato desconhecido |

Testes: `tests/quilpatch.test.mjs` (gerador) e, no app, `QuilPatchFormatTest` (aplica a mesma
`tests/fixtures/quilpatch/correcao.quilpatch`) e `PatchTest` (emulador: dados preservados, Desfazer, troca interrompida).
