# Compactação e backup

## `Quil.archive` (lê zip, 7z, rar, tar, gz, bz2, xz, cab, lha, iso, cpio; cria zip, 7z, tar, tar.gz)
```js
await Quil.archive.create(['projeto', 'notas.txt'], 'exportar/projeto.zip');
const { entries } = await Quil.archive.list('exportar/projeto.zip');
const r = await Quil.archive.extract('baixado.tar.gz', 'dataset', { overwrite: true, maxBytes: 2 * 1024 ** 3 });
r.skipped   // entradas recusadas (caminhos maliciosos, links)
// 4.13.0
const t = await Quil.archive.test('jogo.part1.rar');                    // {ok, files, bytes} ou {ok: false, error}; não grava nada
await Quil.archive.extract('jogo.part1.rar', 'jogo', { only: ['data'] });  // partes na mesma pasta; passe qualquer uma
await Quil.archive.create('projeto', 'projeto.7z', { password: senha });   // 7z com AES-256
```
- A leitura roda num processo isolado. Extrair é tudo ou nada: se falhar, a pasta fica como estava.
- A soma de cada arquivo é conferida em zip, 7z, tar.gz/bz2/xz, rar, cab e lha: danificado dá `bad_archive`, nada é gravado. `.tar`, `.iso` e `.cpio` puros não guardam soma; se o dado importa, confira com um SHA-256 seu.
- Antes da 4.13.0 só zip, tar e gz: `minQuil` ou trate `unsupported_format`.
- RAR: abre 4 e 5, sólido e dividido; **com senha não abre** (`unsupported_encryption`) e **não se cria** (o formato não permite).
- Erros: `password` (falta ou está errada: peça e tente de novo), `missing_volume`, `unsupported_encryption`, `unsupported_format`, `bad_archive`,
  `too_large`, `zip_bomb`, `exists`, `no_space`.

## `Quil.backup`
```js
await db.close();                                                        // bancos precisam estar fechados
await Quil.backup.export({ downloadName: 'estoque.qbk', password: senha });  // Download/<app>/ (storage.files)
// restaurar: o usuário escolhe o arquivo
const [info] = await Quil.files.pick({});
await Quil.fs.writeFile('restaurar.qbk', await Quil.files.read(info));
await Quil.backup.import('restaurar.qbk', { password: senha });
```
Inclui arquivos privados e bancos SQLite. NÃO inclui `Quil.secrets`, chaves do Keystore, `localStorage`/IndexedDB:
exporte esses dados você mesmo, se fizer sentido (o backup integral abaixo e a passagem para outro aparelho os levam).

## Backup integral do Quil (`.quilbackup`, V5)

O usuário exporta TUDO o que o Quil guarda em Ajustes > Backup e restauração: os apps, `Quil.fs`, `Quil.sql`,
`Quil.storage`, o armazenamento do navegador de cada app (localStorage, IndexedDB, OPFS da máquina virtual), as
configurações, o Linux nativo e os projetos do agente. Com senha, o arquivo é cifrado e pode levar os segredos
(`Quil.secrets`) e as chaves de bancos cifrados, que são recifrados no aparelho de destino. A restauração confere cada
arquivo (SHA-256) antes de trocar qualquer coisa. Testado no emulador com instalação limpa.

O que isso muda para o app:
- Guarde os dados do usuário no Quil (`Quil.fs`, `Quil.sql`, `Quil.storage`, IndexedDB): tudo vai no backup.
- Não guarde nada importante só na memória ou fora do Quil.
- Segredos com `auth: true` (exigem digital/PIN) NÃO vão no backup: depois de restaurar, o app precisa pedir de novo.
- Permissões do Android, acessos especiais e contas conectadas não são exportáveis: depois de restaurar, o app deve
  tratar "permissão ainda não concedida" normalmente.
- `Quil.backup.export/import` (deste módulo) continua sendo o backup de UM app, feito pelo próprio app.

