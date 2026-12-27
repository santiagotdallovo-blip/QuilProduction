// Parte Node de tools/since-historico.py (V5 R6): para cada SDK montado (um arquivo por versão), lista as funções públicas
// de window.Quil e os métodos nativos que ele chama, com os mesmos critérios de tools/sdk-check.mjs.
// Uso: node tools/since-historico.mjs <pasta com vX.Y.Z.js montados>  →  JSON {versão: {functions, methods, erro?}}
import fs from 'node:fs';
import path from 'node:path';
import { load, walk, nativeCalls } from './sdk-check.mjs';

const dir = process.argv[2];
if (!dir) { console.error('uso: node tools/since-historico.mjs <pasta>'); process.exit(2); }
const out = {};
for (const f of fs.readdirSync(dir).filter((x) => /^v\d+\.\d+\.\d+\.js$/.test(x)).sort()) {
  const version = f.slice(1, -3);
  const source = fs.readFileSync(path.join(dir, f), 'utf8');
  try {
    const { Quil } = load(source);
    out[version] = { functions: walk(Quil, '', []).sort(), methods: nativeCalls(source) };
  } catch (e) {
    out[version] = { functions: [], methods: nativeCalls(source), erro: String(e && e.message || e) };
  }
}
process.stdout.write(JSON.stringify(out));
