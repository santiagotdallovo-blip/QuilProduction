// Funções compartilhadas pelos scripts da skill (Node 18+, sem dependências).
import fs from 'node:fs';
import path from 'node:path';

export const IGNORED = (rel) => {
  const parts = rel.split('/');
  const last = parts[parts.length - 1];
  return parts[0] === '__MACOSX' || last === '.DS_Store' || last.toLowerCase() === 'thumbs.db';
};

/** Lista os arquivos do app (caminhos relativos com "/"), sem links e sem lixo do sistema. */
export function listFiles(root) {
  const out = [];
  (function walk(dir, prefix) {
    for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
      const rel = prefix ? `${prefix}/${e.name}` : e.name;
      if (IGNORED(rel)) continue;
      if (e.isSymbolicLink()) throw new Error(`links simbólicos não são permitidos: ${rel}`);
      if (e.isDirectory()) walk(path.join(dir, e.name), rel);
      else if (e.isFile()) out.push(rel);
    }
  })(root, '');
  return out.sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
}

const SCRIPT_RE = /<script\b[^>]*\btype\s*=\s*(["'])\s*quil\+json\s*\1[^>]*>([\s\S]*?)<\/script/i;

export function embeddedManifest(html) {
  const m = SCRIPT_RE.exec(html);
  return m ? m[2] : null;
}

/** Manifesto de uma pasta de app (quil.json na raiz, senão o bloco do HTML de entrada). */
export function readAppManifest(root) {
  const qj = path.join(root, 'quil.json');
  if (fs.existsSync(qj)) {
    const manifest = JSON.parse(fs.readFileSync(qj, 'utf8').replace(/^﻿/, ''));
    return { manifest, source: 'quil.json', entry: pickEntry(root, manifest.entry) };
  }
  const entry = pickEntry(root, undefined);
  const raw = embeddedManifest(fs.readFileSync(path.join(root, entry), 'utf8'));
  return { manifest: raw ? JSON.parse(raw) : null, source: raw ? entry : null, entry };
}

export function pickEntry(root, declared) {
  const wanted = declared || 'index.html';
  if (fs.existsSync(path.join(root, wanted))) return wanted;
  if (declared) throw new Error(`o arquivo de entrada «${declared}» não existe`);
  const htmls = fs.readdirSync(root).filter((f) => /\.html?$/i.test(f));
  if (htmls.length === 1) return htmls[0];
  throw new Error('sem index.html: informe "entry" no quil.json');
}
