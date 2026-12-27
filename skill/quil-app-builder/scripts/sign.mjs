#!/usr/bin/env node
// Assina um pacote do Quil (opcional). A mesma chave em todas as versões faz o Quil reconhecer o autor.
//   node sign.mjs keygen minha-chave.pem
//   node sign.mjs sign pasta-do-app --key minha-chave.pem      -> grava pasta-do-app/quil.sig.json
//   node sign.mjs verify pasta-do-app
// GUARDE a chave privada fora do app e nunca a publique.
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { listFiles, readAppManifest } from './quil-lib.mjs';

const SIG = 'quil.sig.json';

export function payload(id, version, files) {
  let s = `quil-sig-v1\n${id}\n${version}\n`;
  for (const p of Object.keys(files).sort((a, b) => (a < b ? -1 : a > b ? 1 : 0))) s += `${p}\n${files[p]}\n`;
  return Buffer.from(s, 'utf8');
}

const sha256 = (f) => crypto.createHash('sha256').update(fs.readFileSync(f)).digest('hex');
export const fingerprint = (spki) => crypto.createHash('sha256').update(spki).digest('hex').toUpperCase().match(/../g).join(':');

function manifestOf(root) {
  const { manifest } = readAppManifest(root);
  if (!manifest || !manifest.id || !manifest.version) throw new Error('o pacote precisa de um manifesto com id e version');
  return manifest;
}

export function signDir(root, privatePem) {
  const key = crypto.createPrivateKey(privatePem);
  if (key.asymmetricKeyType !== 'ec') throw new Error('use uma chave EC P-256 (node sign.mjs keygen)');
  const m = manifestOf(root);
  const files = {};
  for (const rel of listFiles(root)) if (rel !== SIG) files[rel] = sha256(path.join(root, rel));
  const spki = crypto.createPublicKey(key).export({ type: 'spki', format: 'der' });
  const signature = crypto.sign('sha256', payload(m.id, m.version, files), key);
  fs.writeFileSync(path.join(root, SIG), JSON.stringify({
    format: 'quil-sig-v1', algorithm: 'SHA256withECDSA', publicKey: spki.toString('base64'), files, signature: signature.toString('base64'),
  }, null, 1));
  return { files: Object.keys(files).length, fingerprint: fingerprint(spki) };
}

export function verifyDir(root) {
  const o = JSON.parse(fs.readFileSync(path.join(root, SIG), 'utf8'));
  const m = manifestOf(root);
  const actual = listFiles(root).filter((f) => f !== SIG);
  const declared = Object.keys(o.files);
  const problem = declared.find((f) => !actual.includes(f)) || actual.find((f) => !declared.includes(f)) || declared.find((f) => sha256(path.join(root, f)) !== o.files[f]);
  if (problem) throw new Error(`arquivo diferente do assinado: ${problem}`);
  const spki = Buffer.from(o.publicKey, 'base64');
  const key = crypto.createPublicKey({ key: spki, type: 'spki', format: 'der' });
  if (!crypto.verify('sha256', payload(m.id, m.version, o.files), key, Buffer.from(o.signature, 'base64'))) throw new Error('assinatura não confere');
  return { files: declared.length, fingerprint: fingerprint(spki) };
}

if (process.argv[1] && path.basename(process.argv[1]) === 'sign.mjs') {
  const [cmd, target, ...rest] = process.argv.slice(2);
  try {
    if (cmd === 'keygen' && target) {
      if (fs.existsSync(target)) throw new Error('o arquivo já existe: escolha outro nome (não sobrescrevo chaves)');
      const { privateKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
      fs.writeFileSync(target, privateKey.export({ type: 'pkcs8', format: 'pem' }), { mode: 0o600 });
      console.log(`chave criada em ${target} — guarde em local seguro e não publique`);
    } else if (cmd === 'sign' && target && rest[0] === '--key' && rest[1]) {
      const r = signDir(target, fs.readFileSync(rest[1]));
      console.log(`assinados ${r.files} arquivos · chave ${r.fingerprint}`);
    } else if (cmd === 'verify' && target) {
      const r = verifyDir(target);
      console.log(`ok: ${r.files} arquivos · chave ${r.fingerprint}`);
    } else {
      console.log('uso: keygen <chave.pem> | sign <pasta> --key <chave.pem> | verify <pasta>');
      process.exit(2);
    }
  } catch (e) {
    console.error('erro: ' + e.message);
    process.exit(1);
  }
}
