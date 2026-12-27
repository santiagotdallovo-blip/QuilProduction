# Cripto, biometria e segredos

## WebCrypto da página (sempre disponível)
`crypto.subtle` faz SHA, HMAC, AES-GCM, RSA, ECDSA, PBKDF2 em memória.

## Chaves no Android Keystore (`Quil.crypto`)
Não exportáveis; opcionalmente exigem digital/PIN.
```js
await Quil.crypto.createKey('dados', { type: 'aes', overwrite: false }).catch(e => { if (e.code !== 'exists') throw e; });
const box = await Quil.crypto.encrypt('dados', 'texto secreto', { aad: 'cliente-42' });  // {iv, data}
const claro = new TextDecoder().decode(await Quil.crypto.decrypt('dados', box, { aad: 'cliente-42' }));

await Quil.crypto.createKey('assina', { type: 'ec', auth: true });      // exige autenticação recente
if (await Quil.auth.confirm({ title: 'Assinar pedido' })) {
  const sig = await Quil.crypto.sign('assina', payload);
  const { spki } = await Quil.crypto.publicKey('assina');                // envie ao servidor para verificar
}
const { hex } = await Quil.crypto.hashFile('downloads/modelo.gguf');     // arquivo grande, sem carregar na página
```

## Cofre (`Quil.secrets`)
```js
await Quil.secrets.set('apiKey', campo.value);
const key = await Quil.secrets.get('apiKey');       // null se não houver
await Quil.secrets.rotate();                        // troca a chave e recifra
```
### Regras por segredo (3.5.0)
```js
// A chave só entra em pedidos para este destino e o JavaScript nunca a lê de volta:
await Quil.secrets.set('api', campo.value, { hosts: ['api.exemplo.com'] });
await Quil.http.fetch('https://api.exemplo.com/v1', { headers: { Authorization: 'Bearer ' + Quil.secrets.placeholder('api') } });
await Quil.secrets.set('pin', valor, { auth: true });                 // exige bloqueio de tela + autenticação recente
await Quil.secrets.set('sessao', token, { expiresAt: Date.now() + 3600e3 });
(await Quil.secrets.info('api')).exportable;   // false
```
Erros: `secret_not_exportable`, `secret_host_denied`, `secret_expired`, `auth_required`, `auth_unavailable`.
O placeholder funciona em cabeçalhos de `http.fetch/stream`, `download` e `ws`, só para https ou o próprio aparelho.
Nunca grave segredos em `localStorage`, `fs` sem cifrar, logs ou na URL.

## Biometria (`Quil.auth`)
```js
const { deviceSecure } = await Quil.auth.available();
if (deviceSecure && !(await Quil.auth.confirm({ title: 'Abrir cofre' }))) return;
```
