# SQLite (`Quil.sql`) — sem permissão

SQLite do Android: transações, índices, FTS4 (não há FTS5), JSON1, bancos de GB, um conjunto por app.
```js
const db = await Quil.sql.open('crm.db');
await db.exec('PRAGMA foreign_keys = ON');
const { user_version } = await db.get('PRAGMA user_version');
if (user_version < 1) {
  await db.batch([
    'CREATE TABLE clientes(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, tel TEXT, criado TEXT DEFAULT CURRENT_TIMESTAMP)',
    'CREATE INDEX idx_clientes_nome ON clientes(nome)',
    'CREATE VIRTUAL TABLE busca USING fts4(nome, notas)',
    'PRAGMA user_version = 1'
  ]);
}
const r = await db.exec('INSERT INTO clientes(nome, tel) VALUES (?, ?)', ['Ana', '1199']);  // {changes, lastInsertId}
const linhas = await db.query('SELECT * FROM clientes WHERE nome LIKE ? ORDER BY nome LIMIT 100', ['A%']);
const um = await db.get('SELECT * FROM clientes WHERE id = ?', [r.lastInsertId]);
await db.batch(itens.map(i => ({ sql: 'INSERT INTO itens(nome) VALUES (?)', params: [i] })));   // uma transação
await db.close();                       // feche antes de Quil.backup.export
```
- (4.12.0) Ler, decidir e gravar com segurança: `await db.transaction(async tx => { const c = await tx.get('SELECT saldo FROM conta WHERE id=?', [1]); if (c.saldo < v) throw new Error('saldo'); await tx.exec('UPDATE conta SET saldo = saldo - ? WHERE id=?', [v, 1]); });` — se a função falhar, nada fica gravado. Dentro dela use só `tx`.
- Parâmetros: número, texto, null, booleano, `Uint8Array` (BLOB). Inteiros acima de 2^53 voltam como texto.
- Um comando por chamada. Bloqueados: ATTACH/DETACH, load_extension, VACUUM INTO e PRAGMAs perigosos.
- Resultado até ~32 MB: pagine com `LIMIT`.
- Dados iniciais: leia `.json`/`.sql` do pacote e grave com `db.batch` na primeira execução.
- Cifrado: guarde valores sensíveis cifrados com `Quil.crypto.encrypt` (chave no Keystore).

## Banco cifrado (4.0.0)
```js
const db = await Quil.sql.open('cofre', { encrypted: true });            // chave do aparelho (Keystore), sem senha
const p = await Quil.sql.open('portatil', { password: senhaDoUsuario });  // senha de 8+ caracteres; nunca no código
```
O mesmo SQL funciona. Abrir com a senha errada, ou sem criptografia um arquivo cifrado, falha com `wrong_key` (o
arquivo não é apagado). Sem senha: a chave não sai do aparelho — se o app for removido, o banco não pode ser
recuperado, nem de um backup. Para mover dados entre aparelhos, use `password`.
