// Antes de restaurar OFFLINE: cada pacote do lock está no cache do npm do app, com o mesmo hash?
// Roda como: node -e "<este texto>" -- <pasta do cache (~/.npm)>   com {"packages": {"node_modules/x": {...}}} no stdin
const fs = require('fs');
const path = require('path');
const cache = process.argv[1];
const lock = JSON.parse(fs.readFileSync(0, 'utf8'));
const byUrl = new Map(); // url do tarball -> Set de integrity
const PREFIX = 'make-fetch-happen:request-cache:';
function walk(d) {
  let list = [];
  try { list = fs.readdirSync(d, { withFileTypes: true }); } catch (e) { return; }
  for (const f of list) {
    const p = path.join(d, f.name);
    if (f.isDirectory()) { walk(p); continue; }
    for (const line of fs.readFileSync(p, 'utf8').split('\n')) {
      const i = line.indexOf('\t');
      if (i < 0) continue;
      try {
        const e = JSON.parse(line.slice(i + 1));
        if (e.key && e.key.indexOf(PREFIX) === 0 && e.integrity) {
          const u = e.key.slice(PREFIX.length);
          if (!byUrl.has(u)) byUrl.set(u, new Set());
          byUrl.get(u).add(e.integrity);
        }
      } catch (e) { /* linha corrompida: ignora */ }
    }
  }
}
walk(path.join(cache, '_cacache', 'index-v5'));
function hasContent(integrity) {
  const m = /^(sha\d+)-(.+)$/.exec(integrity || '');
  if (!m) return false;
  const hex = Buffer.from(m[2], 'base64').toString('hex');
  return fs.existsSync(path.join(cache, '_cacache', 'content-v2', m[1], hex.slice(0, 2), hex.slice(2, 4), hex.slice(4)));
}
const problems = [];
let ok = 0;
for (const [p, e] of Object.entries(lock.packages || {})) {
  if (!p || e.link || !e.resolved) continue;
  const known = byUrl.get(e.resolved);
  const name = e.name || p.split('node_modules/').pop();
  if (!known) problems.push({ code: 'artifact_missing', name, version: e.version, path: p, detail: 'fora do cache do app' });
  else if (!known.has(e.integrity)) problems.push({ code: 'hash_mismatch', name, version: e.version, path: p, expected: e.integrity, actual: Array.from(known)[0] });
  else if (!hasContent(e.integrity)) problems.push({ code: 'artifact_missing', name, version: e.version, path: p, detail: 'índice sem o conteúdo' });
  else ok++;
}
process.stdout.write(JSON.stringify({ ok, problems }));
