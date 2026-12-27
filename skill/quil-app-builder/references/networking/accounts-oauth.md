# Contas conectadas (OAuth 2.0 / OIDC, Google do aparelho)

> **Só precisa saber QUEM está usando?** Não peça Google: `const user = await Quil.login()` (4.12.0) abre a tela de perfis do próprio Quil,
> sem servidor, sem senha no app e sem permissão. Devolve `{id, name, emoji, picture, storage}`; `id` é só deste app, `user.storage` guarda os dados
> de cada pessoa, `Quil.login.current()` diz quem já entrou, `user.verify()` pede o PIN ou a digital de novo e `user.getToken({nonce, audience})` dá um
> JWT ES256 que um servidor seu pode conferir com `user.publicKey`. Cancelar rejeita com `cancelled`: deixe o app usável sem entrar.
> O perfil vale neste aparelho; não prova identidade a terceiros.

O app **nunca** recebe senha nem token. Ele recebe um *handle* (o `id` da conta) e chama APIs por
`Quil.accounts.fetch`, que injeta o token só nos hosts declarados da conta. **Cada conta conectada é do app que a
conectou**: login, tokens e escopos próprios; outro app não vê nem usa o handle (cada app faz o próprio login — o
navegador costuma lembrar a sessão, então é rápido). Permissão do manifesto: `network.internet` (provedor na rede
local: também `network.local`).

## Google (conta do aparelho)

```js
// mostra o seletor de contas do Android e a tela de consentimento do Google
const conta = await Quil.accounts.connect({ provider: 'google', scopes: ['drive.file'] });
const { files } = await Quil.google.drive.folder(conta, 'root');
const quota = await Quil.google.drive.about(conta);          // armazenamento usado/limite
const pdf = await Quil.google.drive.exportAs(conta, docId, 'application/pdf');
await Quil.google.drive.upload(conta, 'nota.txt', 'olá', { mimeType: 'text/plain' });
const perfil = await Quil.google.gmail.profile(conta);        // escopo 'gmail.readonly'
```

Escopos curtos: `drive.file` (só o que o app criou ou o usuário abriu nele — o mínimo), `drive.readonly`, `drive`,
`gmail.readonly`, `gmail.send`, `calendar.readonly`, `calendar.events`, `tasks`, `contacts.readonly`, `email`, `profile`.
Peça o mínimo; escopos sensíveis/restritos exigem verificação do Google para uso público.

**Requisito que nenhum app resolve sozinho:** o Google só entrega tokens se o Quil estiver registrado como cliente
OAuth **Android** (nome do pacote + SHA-1 do certificado) num projeto do Google Cloud, com as APIs ativadas e a tela de
consentimento configurada. Ajustes > Contas conectadas mostra o pacote e o SHA-1. Sem isso, `connect` falha com
`not_registered` (DEVELOPER_ERROR do Play services). Sem Play services: `no_play_services`.

## Qualquer provedor OAuth 2.0 / OpenID Connect

```js
await Quil.accounts.addProvider({            // o usuário confirma; nada é conectado ainda
  id: 'meu-idp', name: 'Meu provedor', issuer: 'https://login.exemplo.com',   // descoberta OIDC
  clientId: 'ID do app cadastrado no provedor', scopes: ['openid', 'email', 'api.read'],
  apiHosts: ['api.exemplo.com'],             // '.exemplo.com' = domínio e subdomínios
});
const conta = await Quil.accounts.connect({ provider: 'meu-idp' });   // navegador do sistema (Custom Tab)
const r = await Quil.accounts.fetch(conta, 'https://api.exemplo.com/v1/itens');
if (r.ok) console.log(await r.json());
```

- O provedor proposto fica no espaço do app (outro app não o usa nem o substitui) e é imutável: mudar a definição exige
  outro `id`. O diálogo mostra ao usuário os servidores de login/token e os hosts que receberão o token.
- Regras: hosts de API específicos (nada de `.`, `.com`, `.co.uk`; IP/nome local só com `allowHttpLocal`); o endpoint de
  token precisa estar no servidor da autorização ou do emissor; a descoberta OIDC não pode trocar esses servidores.
- O Quil não segue redirecionamentos nas chamadas (um 3xx volta ao app, sem token) e recusa destinos na rede local ou
  no próprio aparelho, salvo provedor local declarado.
- Endereço de retorno para cadastrar no provedor: `<pacote do Quil>:/oauth2redirect` (aparece em `Quil.accounts.providers()`).
- O Quil usa Authorization Code + PKCE S256, `state` e `nonce` de uso único, e confere o `id_token` (assinatura RS256/ES256
  pelo JWKS, emissor, audiência/azp, validade e nonce). Qualquer divergência: erro `rejected` com o motivo. Se a rede cair na volta do
  login, o erro é `network_error` ou `timeout`: ofereça "tentar de novo" (o código de autorização vale uma vez só, então chame `connect` outra vez).
- Renova sozinho com o `refresh_token` (aceita rotação). Sem refresh: `reauth` → chame `connect` de novo.
- `disconnect` (com confirmação) e `release` (sem) revogam no provedor (RFC 7009) quando há endpoint de revogação.
- Handle de outro app: `permission_denied`; handle desconectado: `not_found`. Host fora da conta: `network_blocked`.
- Backup: contas e autorizações vão; os tokens não (presos ao aparelho). Depois de restaurar, `reauth`/`disconnected`.

## Erros

`rejected`, `not_registered`, `reauth`, `disconnected`, `provider_changed`, `provider_exists`, `cancelled`, `permission_denied`, `network_blocked`,
`no_play_services`, `sign_in_required`, `scope`, `bad_provider`, `google_error`.
