// Inventário da pasta npm do app. Roda como: node -e "<este texto>" -- <pasta> [full]
// Lê só o que o npm já gravou (package-lock.json visível e node_modules/.package-lock.json): nada é executado.
const fs = require('fs');
const path = require('path');
const dir = process.argv[1];
const full = process.argv[2] === 'full';
const read = (f) => { try { return JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8')); } catch (e) { return null; } };
const visible = read('package-lock.json');
const hidden = read(path.join('node_modules', '.package-lock.json'));
const pkg = read('package.json');
const source = hidden || visible || {};
const wanted = new Set(Object.keys(Object.assign({}, pkg && pkg.dependencies, pkg && pkg.devDependencies, pkg && pkg.optionalDependencies)));
const packages = [];
for (const [p, e] of Object.entries(source.packages || {})) {
  if (!p || e.link) continue;
  const name = e.name || p.split('node_modules/').pop();
  const top = p.indexOf('node_modules/') === 0 && p.lastIndexOf('node_modules/') === 0;
  const license = typeof e.license === 'string' ? e.license : (e.license && e.license.type) || '';
  packages.push({
    name, version: e.version, path: p, resolved: e.resolved || null, integrity: e.integrity || null, license,
    installScript: !!e.hasInstallScript, os: e.os || null, cpu: e.cpu || null, dev: !!e.dev, optional: !!e.optional,
    direct: top && wanted.has(name),
  });
}
packages.sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : 0));
const out = {
  node: process.version, platform: process.platform, arch: process.arch,
  lockfileVersion: source.lockfileVersion || null, hasLock: !!visible, hasPackageJson: !!pkg, packages,
};
if (full) { out.packageJson = pkg; out.packageLock = visible; }
process.stdout.write(JSON.stringify(out));
