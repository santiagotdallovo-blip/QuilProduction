# Dependências do app: inventário, lock, restauração offline, conflitos, licenças (4.8.0)

`Quil.packages` instala (`install/remove/update/search/list`, veja [linux.md](linux.md) e [termux.md](termux.md)) e, desde a
4.8.0, também **sabe o que o app tem instalado** e **volta a esse estado**: `inventory`, `lock`, `verify`, `restore`,
`conflicts`, `licenses`, `signatures` e `cache`. Funciona no **Linux nativo** (permissão `termux` + Modo de código
confiável: pip, npm e pkg) e na **máquina virtual** (permissão `linux`: pip, npm e apk). Em qualquer outro motor responde
`unsupported`.

> Estado da prova: pip, npm e pkg foram testados de ponta a ponta no Linux nativo (emulador x86_64, Android 17). Na máquina
> virtual (apk), o inventário (com a imagem base separada do que o app instalou), o lock, a conferência, a remoção de um pacote
> (aparece como ausente), a restauração online e a nova execução foram testados com o Lua 5.4. ARM não foi exercitado em nenhum
> dos dois. Veja o fim deste guia.

## O que fica onde (nada é compartilhado entre apps)

Cada app tem o próprio Linux, e **dentro dele** o próprio ambiente de dependências:

| Camada | Onde | Quem trava |
|---|---|---|
| pip | `~/quil/<id>/venv` (ambiente só do app) + depósito de rodas `~/quil/<id>/store/pip` | `lock()` guarda o nome, a versão, o **sha256 da roda** e as etiquetas (ABI) |
| npm | `~/quil/<id>/node` (`package.json` + `package-lock.json`) | o `integrity` (sha512) do lock do próprio npm; o cache npm do app guarda os tarballs |
| pkg (Linux nativo) / apk (máquina virtual) | os pacotes do sistema **que o app instalou** (o que veio de fábrica fica de fora) | nome + versão exata |

Dois apps podem ter versões diferentes do mesmo pacote sem se ver; apagar um app apaga o depósito e os caches dele; os
caches **não** são compartilhados (uma versão errada ou adulterada em um app nunca chega a outro, e não há como um app ler
dados de outro por dentro de um cache). O único compartilhamento é o que já vem pronto no APK (runtimes e imagem base,
somente leitura).

## Uso

```js
await Quil.packages.install(['six==1.16.0'], { manager: 'pip' });
await Quil.packages.install(['is-number@7.0.0'], { manager: 'npm' });

const inv  = await Quil.packages.inventory();            // tudo que está instalado: versão, licença, origem, camada
const lock = await Quil.packages.lock();                 // 'quil-lock/2': guarde onde quiser (Quil.fs, SQL...)
const ok   = await Quil.packages.verify(lock);           // {ok, problems:[{code, manager, name, expected, actual}]}

// mais tarde, mesmo sem internet, num app que perdeu o ambiente:
const r = await Quil.packages.restore(lock, { offline: true });   // {ok, plan, applied, warnings, problems}

const c = await Quil.packages.conflicts();               // dependências quebradas (pip check, npm ls, dpkg --audit)
const l = await Quil.packages.licenses({ policy: { deny: ['strong-copyleft'] } });
const s = await Quil.packages.signatures();              // assinaturas onde o ecossistema oferece
await Quil.packages.cache.usage();  await Quil.packages.cache.clean({ pip: true, npm: true, store: true });
```

`lock()` sem argumentos devolve o formato novo; `lock({ legacy: true })` devolve o antigo `quil-apk-lock/1` (só apk, sem
hashes) e `restore` aceita os dois.

## Garantias da restauração

`restore(lock, { offline?, allowScripts?, dryRun?, policy?, managers? })` confere **tudo antes de mexer em qualquer coisa**:

1. o `digest` do lock (qualquer byte alterado: `lock_tampered`);
2. o motor e a ABI (arquitetura, versão e ABI do Python, Node, sistema): `engine_mismatch` / `abi_mismatch`. Roda compilada
   (não pura) feita para outra ABI **nunca** é instalada; sem roda e só com código-fonte, `build_blocked` (o Quil não compila
   código baixado por conta própria);
3. a política de licenças (`license_denied`);
4. no Linux nativo, uma **confirmação ao usuário** com o resumo do que vai mudar (`cancelled` se recusar).

Depois aplica, na ordem pacotes do sistema → pip → npm. Cada camada troca o diretório inteiro de uma vez e **volta ao que
estava** se qualquer coisa falhar (`e.rolledBack === true`): `hash_mismatch` (o arquivo não bate com o hash do lock),
`artifact_missing` (offline e o arquivo não está no depósito do app), `restore_failed`, `version_unavailable` (pacote do
sistema: o repositório só mantém a versão mais recente), `manager_missing`. Nada é instalado "escondido": a lista do plano
(`dryRun: true`) é exatamente o que será feito, e scripts de instalação do npm **não rodam** (`allowScripts: true` libera).

`offline: true` é imposto pelo **sistema operacional** (o processo roda sem rede, mesmo que o app tenha `network.internet`),
não por uma bandeira que o programa poderia ignorar. Para pacotes do sistema não há depósito: com versão diferente da
instalada, `offline` devolve `artifact_missing`; se já está na versão exata, nada é necessário.

## Hashes e assinaturas: o que cada ecossistema dá

- **pip**: o PyPI não assina rodas. O `lock()` calcula o sha256 da roda que baixou (confiança no primeiro uso) e a restauração
  recusa qualquer roda que não bata. Depois do primeiro lock o hash é imutável.
- **npm**: o lock do npm já traz o `integrity` (sha512) do registro; `signatures()` roda `npm audit signatures` (precisa de
  internet) e confere a assinatura que o registro deu a `nome@versão:integrity` de cada pacote instalado (medido: `audited 1,
  verified 1`). Pacote com assinatura inválida deixa `ok: false`. **Duas camadas, dois guardas**: a assinatura vale para o
  `integrity` do registro e o npm não relê os bytes locais; adulterar o `integrity` registrado em `package-lock.json` e em
  `node_modules/.package-lock.json` **não** muda o `signatures()` (continuou `verified`), mas `verify(lock)` acusou
  `hash_mismatch` no pacote alterado. Por isso use as duas conferências: `signatures()` para a origem, `verify()` para o que está
  em disco. O ramo `invalid` do `signatures()` só foi exercitado em teste de unidade, com a saída do npm descrita na documentação dele.
- **pkg (apt)**: o índice do repositório é assinado (`InRelease` + chaves do termux-keyring) e o apt só instala o que bate com o
  SHA256 do índice; `signatures().pkg` confirma que há índice assinado, chaves instaladas e nenhuma opção insegura
  (`trusted=yes`, `allow-insecure`).
- **apk**: confere com as chaves de `/etc/apk/keys`; `signatures().apk` informa as chaves e opções inseguras (não testado).

## Licenças

Cada entrada do inventário traz a licença que o ecossistema declara (metadados do pip e do npm; no pkg, o arquivo de licença do
pacote). Para pacotes do Linux nativo a origem é informada (`licenseSource`): `symlink` (o Termux liga o `copyright` a uma
licença SPDX: exato), `texto` (reconhecida pelo texto dos arquivos de licença: aproximado), `herdada` (pacote separado de outro:
vale a licença do original) ou `nenhuma`. As classes (`permissive`, `weak-copyleft`, `strong-copyleft`, `network-copyleft`,
`public-domain`, `unknown`) são **uma triagem**, não parecer jurídico: licenças compostas valem pela mais restritiva e o
que não foi reconhecido fica `unknown`.

## Limites e lacunas conhecidos

- Pacotes do sistema só voltam **online** e só na versão que o repositório ainda oferece.
- `lock()` precisa de internet na primeira vez se a roda não estiver no cache do pip do app (para guardar a roda no depósito).
- Pacotes pip sem roda (só código-fonte) não são restaurados offline nem compilados pelo Quil (`build_blocked`).
- Sem linha de base (ambiente do Termux criado antes da 4.8.0) o lock avisa `baseline_missing` e inclui os pacotes de fábrica.
- Cota do depósito de rodas: 512 MB por app.
- **Não testado**: restauração offline no apk da máquina virtual (o repositório só mantém a versão atual); o conteúdo de
  `signatures().apk` (a chamada rodou na máquina virtual e respondeu, mas o teste só conferiu que veio uma resposta); Ruby, PHP, C,
  C++, Go e Java na máquina virtual; ARM64; Termux de outra versão.
