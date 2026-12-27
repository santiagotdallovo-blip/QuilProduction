# Linux nativo do Quil (permissão `termux`)

> **O app Termux nunca é usado, e desde a 4.13.0 nada vem do Termux.** O Quil não o procura, não o chama e não pede
> permissão para isso. Os nomes `termux.*` ficaram por compatibilidade e levam aos motores do **próprio Quil**:
> - **Linux nativo** (`internal`): um **Alpine 3.25** que vem dentro do APK (bash, coreutils, Python, Node, Git, compilador C,
>   `apk`), instalado sem internet, na velocidade do processador e sem root. Só existe com o **Modo de código confiável**,
>   que só o usuário liga em Ajustes; o app não consegue ligá-lo.
> - **Máquina virtual** (`linux`, [linux.md](linux.md)): Alpine x86 isolado dentro do processo do WebView; é o padrão
>   enquanto o modo de código confiável estiver desligado.
>
> **Nunca peça para instalar o Termux.** Para código não confiável ou gerado na hora, prefira os motores isolados
> (máquina virtual, `Quil.python`/`Quil.node` nativos isolados, WebAssembly).

## Quem isola o quê (4.13.0)

`(await Quil.termux.status()).internal.barrier` responde:
- `'kernel'`: o núcleo do Android (Landlock, Linux 5.19 ou mais novo) impede os programas deste app de ler ou gravar os
  arquivos do Quil e dos outros apps, e de alcançar os processos deles. [testado no emulador, Linux 6.12]
- `'none'`: aparelho com núcleo mais antigo. Só o proot troca os caminhos, e **proot não é proteção**: o Quil avisa o
  usuário. Não rode nele nada que você não escreveu.

Em nenhum dos dois casos o programa ganha acesso ao que o app não tem: rede só com `network.internet`, e os arquivos do
app só com `{ appFiles: true }` (aparecem em `/app`, **só leitura**; grave de volta com `Quil.linux.readFile` + `Quil.fs`).

## Qual motor responde

| Manifesto | Modo de código confiável DESLIGADO (padrão) | LIGADO pelo usuário |
|---|---|---|
| só `termux` | máquina virtual (`quil`) | **Linux nativo** (`internal`) |
| `linux` (com ou sem `termux`) | máquina virtual (`quil`) | máquina virtual (`quil`) |

Em qualquer chamada: `{ backend: 'auto' | 'internal' | 'linux' }` (`'external'`, das versões antigas, vale como
`'auto'`). `await Quil.termux.backend()` diz qual seria usado; `Quil.linux.engine()` devolve `'termux-internal'` quando
é o nativo; `(await Quil.termux.status()).trustedMode` diz se o usuário ligou o modo. Pedir `backend: 'internal'` com o
modo desligado falha com `trusted_mode_off`.

## Linux nativo: o que o usuário vê (obrigatório explicar no app)

0. O **Modo de código confiável** precisa estar ligado pelo usuário em Ajustes (aviso permanente na tela inicial enquanto
   ligado): sem ele, `trusted_mode_off` e o SDK usa a máquina virtual.
1. A permissão "Linux nativo" precisa estar em **Permitir** (não "só desta vez"): erro
   `termux_internal_needs_allow`.
2. Na primeira vez (ou a cada execução, se o usuário escolheu assim em Ajustes), o Quil mostra uma confirmação que diz o
   que os programas poderão alcançar neste aparelho. Recusar dá `cancelled`.
3. O Quil instala o Linux que vem no APK na pasta do app (~70 MB), sem internet. Do ambiente vazio até um programa em C
   compilado e rodando: 3,8 s no emulador x86_64.
4. Cada app tem o **próprio** sistema e `$HOME`: pacotes instalados por um app não existem para outro.

```js
async function preparar() {
  const st = await Quil.termux.status();             // sem permissão
  if (st.backend !== 'internal') return tela('Usando a máquina virtual do Quil (isolada). Para o Linux nativo, ligue o Modo de código confiável em Ajustes.');
  try { await Quil.termux.internal.install(); }      // confirmação + extração (o primeiro run faz sozinho)
  catch (e) {
    if (e.code === 'trusted_mode_off') return tela('Ligue o Modo de código confiável em Ajustes (só se confiar neste app).');
    if (e.code === 'termux_internal_needs_allow') return tela('Em Detalhes do app > Permissões, deixe "Linux nativo" em Permitir.');
    if (e.code === 'cancelled') return tela('Sem o Linux nativo este recurso fica desligado.');
    throw e;
  }
}
```

## Executar

```js
const r = await Quil.termux.run('uname', ['-a']);                         // programa + argumentos (sem shell)
const s = await Quil.linux.exec('ls -la "$1" | head', { args: [pasta] });  // bash com valores em $1, $2 (sem injeção)
const b = await Quil.termux.run('cat', ['foto.png'], { binary: true });   // stdout em Uint8Array (só interno)
await Quil.linux.writeFile('projeto/main.py', codigo);                     // caminhos relativos = $HOME
const bytes = await Quil.linux.readFile('projeto/saida.png');
```

- Interno: saídas até **16 MB** cada (`truncated`), `env`, `stdin` binário, tempo-limite e cancelamento de verdade;
  comando inexistente = `exitCode 127`.
- É um Linux comum: `/usr/bin`, `/etc`, `/tmp`, `$HOME`, `#!/bin/sh`, `#!/usr/bin/env python3`. Os caminhos antigos
  (`$PREFIX` e `/data/data/com.termux/files/{usr,home}`) continuam valendo como atalhos.
- A biblioteca C é a **musl**, não a glibc: binários prontos do GitHub "linux-gnu" e rodas `manylinux` do `pip` não
  servem; use os `musllinux`/`musl`, o pacote do `apk`, ou uma [distribuição completa](linux.md#distribuições-completas-4120).
- `umask` 077 (`chmod` quando um programa exigir 0755). Nada do Quil (`LD_LIBRARY_PATH`, `PROOT_*`) chega ao programa.
- Não há `/dev/binder`: `am`, `pm`, `getprop`, `termux-open`, `termux-api` e afins **não funcionam**. Não há `/sdcard` nem `/system`.
- Até 1.000 processos por app; passou disso, `fork` falha.

## Rede

Sem `network.internet` em Permitir, o **sistema** recusa sockets de rede (`socket: Permission denied`) e não há DNS.
Com ela (ou pedindo agora com `{ network: true }`), os programas alcançam internet, rede local e serviços do aparelho e
podem abrir servidores. Revogar a internet encerra os programas que rodam com rede.

## Pacotes

```js
await Quil.packages.install(['python', 'git']);                  // vêm no Quil: instalam sem internet
await Quil.packages.install(['ffmpeg']);                         // o resto vem da Alpine (pede network.internet)
await Quil.packages.install(['requests'], { manager: 'pip' });   // venv só do app
await Quil.packages.install(['express'], { manager: 'npm' });    // node_modules só do app
```
O usuário confirma cada instalação. O gerenciador é o `apk`; `pkg install`, `apt install` e os nomes do Termux (`python`,
`golang`, `openjdk-21`, `build-essential`) são traduzidos. Pacotes `.deb` do Termux **não servem**. Compiladores passam de
500 MB: avise antes.

```js
// pip e npm instalam no ambiente do app: valide o que acabou de instalar (requests e express, acima) com o Python do
// venv e a partir da pasta do npm. O identificador entra por args ($1): nunca interpole texto da IA ou do usuário no shell.
const id = (await Quil.app.info()).id;
await Quil.linux.exec('"$HOME/quil/$1/venv/bin/python" -c "import requests"', { args: [id] });
await Quil.linux.exec(`cd "$HOME/quil/$1/node" && node -e "require('express')"`, { args: [id] });
```

## Processos em fluxo e terminal real

```js
const p = await Quil.linux.spawn('python', ['-u', 'servidor.py'], { network: true });
p.on('stdout', d => log(new TextDecoder().decode(d)));
await p.write('comando\n'); await p.kill('SIGINT');               // kill() sem argumento = SIGKILL no grupo
const term = await Quil.terminal.open({ cols: 80, rows: 30 });     // PTY direto (sem ttyd, sem porta)
term.on('data', d => xterm.write(d)); xterm.onData(s => term.write(s));
xterm.onResize(({ cols, rows }) => term.resize(cols, rows));
```

## Serviços em segundo plano

```js
await Quil.linux.services.start('api', 'cd ~/projeto && python -m http.server 8000 --bind 127.0.0.1', { network: true });
await Quil.linux.services.logs('api');  await Quil.linux.services.stop('api');
const r = await Quil.http.fetch('http://127.0.0.1:8000/');        // network.loopback
```
No Linux nativo o serviço é um processo do Quil: termina se o Android encerrar o Quil e quando `termux` é revogada. O
Android 12+ trata esses processos como "phantom processes" e pode encerrá-los com o Quil em segundo plano.

## Programas com janela e GPU (4.13.0)

`Quil.linux.spawn(programa, args, { gpu: true })` manda o OpenGL do programa para a GPU do aparelho (Mesa `virpipe` e um
servidor de desenho isolado do Quil). Leia `proc.gpu`: se for `false`, `proc.gpuReason` diz por quê e o programa desenha no
processador, que costuma ser igual ou mais rápido em cenas simples. Meça antes de prometer. Vulkan pela GPU não existe aqui.

## Apps que já tinham o ambiente do Termux (até a 4.12)

Continuam nele até o usuário aceitar a passagem. `status().internal.canMigrate` diz se há o que passar:
```js
const plano = await Quil.termux.internal.migrate({ dryRun: true });   // { files, packages, missing, rebuild }: nada muda
const r = await Quil.termux.internal.migrate({ network: true });       // copia, confere, reinstala pacotes, refaz os venvs
if (r.missing.length) avisar('Sem equivalente na Alpine: ' + r.missing.join(', '));
// não gostou? await Quil.termux.internal.rollback();   gostou? await Quil.termux.internal.forgetOld();  (libera o espaço)
```
Programas compilados no ambiente antigo (`rebuild`) precisam ser compilados de novo: a biblioteca C é outra.

## Limites medidos

- Testado no emulador Android 17 x86_64. ARM64 **não** testado: o tradutor ARM do emulador não permite o ptrace do proot.
  Sem teste em aparelho físico.
- Kernel antigo (< 4.8, comum em Android 8/9): o proot roda sem a aceleração por seccomp (mais lento) e o emulador
  Android 8 x86 mostrou ~1 falha (segfault) a cada 60 comandos encadeados.
- Chamadas de sistema passam pelo ptrace: programas com muita E/S de arquivos ficam mais lentos do que num Linux comum.
- Processos do Linux nativo aparecem em Processos e Execução como "Linux nativo", com botão para parar todos.

## Erros

`trusted_mode_off`, `termux_internal_needs_allow`, `cancelled`, `linux_install_failed`, `migrate_failed`, `already`, `busy`, `unsupported`,
`not_found`, `too_large`; `exit_nonzero` (helpers; `e.result` tem a saída).
