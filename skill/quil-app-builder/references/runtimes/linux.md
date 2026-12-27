# Linux interno (permissão `linux`) — sem Termux, desde o Quil 4.0

Um Linux **Alpine 3.24 de 32 bits** numa máquina virtual (v86) que roda **dentro do próprio app**. Não precisa de Termux,
root nem configuração: declare `"permissions": ["linux"]` e `"minQuil": "4.0.0"`. Para rede (instalar pacotes, HTTP,
Git remoto, SSH) declare também `network.internet` (ou `network.local`).

> **Quer Ubuntu, Debian, Fedora ou Arch de verdade?** Com o Linux **nativo** (permissão `termux` em "Permitir" e o Modo de código
> confiável que o usuário liga em Ajustes) use `Quil.linux.distro` — veja [Distribuições completas](#distribuições-completas-4120).

## O que esperar (medido num emulador Android 17; celulares variam)

| Item | Medido |
|---|---|
| Ligar a máquina | ~25 s (mostre "ligando…" e ligue só quando precisar) |
| CPU | 1 núcleo, emulado: muito mais lento que o processador do celular (ex.: Python somando 1 milhão de quadrados ≈ 8 s) |
| Memória | 128–384 MB (padrão conforme o aparelho; `start({memoryMb})` até 768) |
| Disco | 3 GB de sistema + 2 GB em `/root`; ocupa no aparelho só o que for gravado |
| Rede | saída TCP e DNS (~1 MB/s); entrada só por `Quil.linux.expose` |
| `apk update` | ~45 s; instalar `gcc` ~40 s, `nodejs` ~1 min, `ffmpeg` ~1,5 min |

Já vêm: bash, coreutils, BusyBox, Python 3.14, Git, curl, openssh (cliente), jq, e2fsprogs. O resto com `apk`
(`nodejs npm gcc g++ make musl-dev ffmpeg imagemagick sqlite lua5.4 ruby php perl go rust ...`).

**Não funciona:** programas de 64 bits ou que exijam SSE4/AVX (o **CMake do Alpine quebra**: use `make` ou `samu`);
GPU/câmera/sensores dentro do Linux; `systemd`; (link público: `Quil.tunnel` nativo, ou `provider: 'cloudflare'` com o
cloudflared baixado para dentro do Linux);
Docker; em i686 `long` tem 32 bits (use `long long`/`int64_t`).

## Ligar, executar, ler resultados
```js
Quil.linux.on('state', s => mostrar(s));            // loading, booting, running, stopping, stopped
await Quil.linux.start({ network: true });           // opcional: exec/run ligam sozinhos
const r = await Quil.linux.exec('echo "$1" | tr a-z A-Z', { args: [texto] });  // valores em $1, $2 (nunca concatene)
// r = {ok, exitCode, stdout, stderr, timedOut, truncated, durationMs, backend: 'quil'}
await Quil.linux.run('python3', ['-c', 'print(1+1)'], { timeout: 60000, cwd: '~' });
```
Saída limitada a 4 MB por fluxo. Cancele com `AbortController`: `{ signal: ac.signal }`.

## Processo em fluxo, terminal e serviços
```js
const p = await Quil.linux.spawn('bash', ['-c', 'for i in 1 2 3; do echo $i; sleep 1; done']);
p.on('stdout', bytes => escrever(new TextDecoder().decode(bytes)));
await p.write('entrada\n'); await p.end();            // stdin
await p.kill();                                        // SIGTERM (e SIGKILL depois)
const fim = await p.done;                              // {exitCode, signal, durationMs, timedOut}

// terminal real (PTY) com xterm.js que vem no Quil: <script src="/_quil/linux/xterm.js"></script>
// e <link rel="stylesheet" href="/_quil/linux/xterm.css">  (também /_quil/linux/addon-fit.js)
const term = new Terminal(); term.open(caixa);
const sh = await Quil.terminal.open({ cols: term.cols, rows: term.rows });
sh.on('data', d => term.write(d)); term.onData(s => sh.write(s));
term.onResize(({ cols, rows }) => sh.resize(cols, rows));

await Quil.linux.services.start('api', 'cd /root/api && exec python3 -m http.server 8000 --bind 127.0.0.1');
const res = await Quil.linux.http(8000, { path: '/' });   // {status, headers, body, text(), json()} — até 3 MB
await Quil.linux.services.logs('api'); await Quil.linux.services.stop('api');
```

## Servidor visível na rede (porta do aparelho)
Novo no 4.1.0 (como as duas seções seguintes): declare `"minQuil": "4.1.0"`.
Permissões `linux` + `network.server`. O servidor escuta em `127.0.0.1` dentro do Linux; o Quil abre a porta no aparelho:
```js
await Quil.linux.services.start('web', 'cd /root/site && exec python3 -m http.server 8000 --bind 127.0.0.1');
const x = await Quil.linux.expose(8000, { port: 8080 });   // lanOnly por padrão
mostrar(x.urls);                                            // http://<ip-do-aparelho>:8080 nos outros aparelhos
// ... await x.close();
```
Cada conexão cria um processo na máquina: bom para painel, SSH e poucos usuários; não para carga. Sem autenticação
própria, qualquer um na rede entra: exija senha/token no seu servidor.

## Servidor SSH
```js
const s = await Quil.ssh.serverStart({ authorizedKeys: [chavePublicaDoUsuario], port: 8022 });
mostrar(`ssh -p ${s.port} root@IP-DO-APARELHO`, s.fingerprint);   // peça para conferir a impressão digital
// ... await Quil.ssh.serverStop();
```
Só chaves públicas (senha não é aceita). A primeira vez baixa o `openssh-server` (precisa de `network.internet`).
Quem entra controla a máquina do app (arquivos dela e a rede com as permissões do app): nunca coloque uma chave que o
usuário não tenha informado.

## Continuar rodando com o app fechado
Permissão `background`:
```js
await Quil.background.keepAlive(true, { afterClose: true });   // o usuário confirma; notificação com "Parar"
```
O Quil pede a permissão de notificações do Android (é nela que fica o Parar); se o usuário negar, vem
`android_permission_denied` e o app não pode rodar fechado. Também há "Parar" nos Detalhes do app, no Quil.
Fechar o app (voltar ou tirar dos recentes) deixa a página, a máquina, os serviços e as portas funcionando; reabrir
mostra a mesma página. Acaba com Parar, revogação, atualização/remoção do app, falta de memória ou reinício do
aparelho (não volta sozinho). O Quil segura o processador acordado por até 8 h seguidas; depois disso, com a tela
apagada, o Android pode pausar tudo. Fechado, o app roda numa tela virtual particular do Quil (sem ela o Chromium
congela a página em uns 5 minutos): `document.visibilityState` segue `'visible'`, então pare você mesmo animações e
desenho que gastem bateria, e o tamanho/densidade da tela pode mudar. Sem tela não há diálogos: peça todas as
permissões ANTES de o usuário fechar. Para
tarefas periódicas enquanto roda: `crond` (BusyBox) ou `setInterval` (desacelerado em páginas ocultas). Gasta
bateria: ofereça um botão para parar.

## Backend completo dentro do app (padrão recomendado)
1. Grave o código do servidor (`Quil.linux.writeFile('/root/app/server.py', codigo)`).
2. Instale o que faltar uma vez (`Quil.packages.install(['py3-flask'])`), com barra de progresso (`onStdout`).
3. Inicie como serviço e espere responder (`Quil.linux.http` em laço com tentativas).
4. A interface HTML chama só `Quil.linux.http(porta, {...})`.
Cálculo pesado em laço Python é lento no emulador: faça no JavaScript/WASM do app e use o Linux para o que é do Linux.

## Pacotes, versões e compiladores
```js
await Quil.packages.install(['nodejs', 'npm'], { onStdout: mostrarBytes });  // manager padrão 'apk'
await Quil.packages.install(['requests'], { manager: 'pip' });   // venv do app (precisa py3-pip); rede
await Quil.packages.install(['express'], { manager: 'npm' });    // pasta do app; rede
const lock = await Quil.packages.lock();                          // {format:'quil-apk-lock/1', packages:[...]}
await Quil.packages.restore(lock);                                // reinstala as mesmas versões
const c = await Quil.compiler.c(codigo, { run: true });           // gcc/clang instalados antes
```
`pkg` (nomes do Termux) é aceito e traduzido: `python`→`python3`, `golang`→`go`, `build-essential`→`build-base`.
`pip`/`npm` pela internet não foram testados nesta versão: trate o erro e ofereça o pacote `apk` equivalente.

## Dados e persistência
- `/root` é um disco separado e **sobrevive a atualizações do Quil**; o resto do sistema (inclusive pacotes instalados)
  é recriado quando o Quil traz uma imagem nova. Guarde dados em `/root` e a lista de pacotes (`lock`) para reinstalar.
- Arquivos entre app e Linux: `Quil.linux.writeFile/readFile` (padrão: ler até 8 MB).
- `Quil.linux.reset()` apaga o sistema; `reset({data: true})` apaga também `/root`. Remover o app apaga tudo.
- Backups do Quil e versões anteriores do app **não incluem** o disco do Linux: exporte o que importa (`tar` + `readFile`).
- `Quil.linux.stop()` desliga direito (grava e desmonta). Fechar o app (sem `afterClose`) desliga à força; o disco
  se recupera sozinho.

## Erros e falta de recursos
`permission_denied` (peça a permissão linux), `linux_busy` (mesmo app aberto em outra janela), `linux_error`,
`linux_stopped`, `timeout`, `too_large`, `unsupported` (função que só existe no outro Linux). Sem memória: o comando
termina com código 137 — peça `start({memoryMb: 384})` ou processe em partes.

## Apps antigos (que declaram só `termux`)
O app Termux nunca é usado (V5). Declarando `linux`, `Quil.linux/python/node/compiler/git/ssh/ffmpeg/packages/terminal`
usam a máquina virtual. App que declara só `termux`: usa o **Linux nativo** do Quil (Alpine próprio, velocidade do processador;
[termux.md](termux.md)) se o usuário ligou o Modo de código confiável em Ajustes; senão, a máquina virtual com os
caminhos `/data/data/com.termux/...` e `pkg` → `apk` (também por `{ backend: 'linux' }`). Arquivos gravados num motor
não aparecem no outro. Sem equivalente: comandos
`termux-*` (use as APIs do Quil); comandos agendados do Termux viram `Quil.scheduler` com `script.engine: 'python' |
'node'` (4.4.0). `Quil.tunnel` funciona sem o Termux desde a 4.4.0.
`packages` usa `apk`.

## Distribuições completas (4.12.0)
Permissão `termux` em "Permitir" + Modo de código confiável. Roda na velocidade do processador (proot), com glibc: rodas do `pip`, binários do
GitHub e pacotes `.deb`/`.rpm` comuns funcionam. Testado no emulador x86_64 com Ubuntu 26.04 e Alpine 3.25; em ARM64 não.
```js
const u = await Quil.linux.distro('ubuntu', { onprogress: p => barra.value = p.bytes / p.total });   // instala na primeira vez (o usuário confirma)
await u.install(['python3-numpy', 'gcc'], { onoutput: t => log(t) });       // apt; em Fedora é dnf, no Arch pacman, no Alpine apk
const r = await u.run('python3', ['-c', 'import numpy; print(numpy.__version__)'], { timeout: 60000 });
await u.sh('gcc -O2 "$1" -o /tmp/a && /tmp/a', { args: ['/root/x.c'] });    // valores de fora SEMPRE em args
const t = await u.terminal({ cols: 80, rows: 24 });                          // PTY para um xterm.js
await u.services.start('api', 'python3 -m http.server 8080', { network: true });
await Quil.linux.distro.available();  await Quil.linux.distro.list();  await u.usage();  await u.remove();
```
- Nomes curtos: `ubuntu`, `ubuntu-24.04`, `debian`, `alpine`, `fedora`, `arch`, `opensuse`, `kali`, `void`; imagem própria: `{ url, sha256 }`.
- Não é root de verdade: sem Docker, `systemd`, módulos do kernel nem portas abaixo de 1024. O isolamento entre apps é o do Linux nativo (`barrier`, em [termux.md](termux.md)).
- Programa com janela: suba um servidor VNC dentro da distribuição e mostre com noVNC; `{ gpu: true }` no `spawn` usa a GPU do aparelho.
- A instalação baixa de 30 a 200 MB (precisa de `network.internet`): avise o tamanho antes (`available()` traz `bytes`).
