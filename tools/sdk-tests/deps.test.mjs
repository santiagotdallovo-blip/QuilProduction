// Testes do gerenciador de dependências do SDK (assets/sdk/11-deps-scripts.js + 12-deps.js) sem emulador:
// as funções puras (licenças, compatibilidade, digest, leitura das saídas) e os caminhos de recusa que acontecem
// ANTES de qualquer alteração (lock adulterado, motor ou ABI diferente, política de licença). Os fluxos que mexem
// em ambientes de verdade são testados no emulador (DependenciesTest).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { webcrypto } from 'node:crypto';

const root = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const sdk = join(root, 'app/src/main/assets/sdk');
const CODE = readFileSync(join(sdk, '11-deps-scripts.js'), 'utf8') + '\n' + readFileSync(join(sdk, '12-deps.js'), 'utf8');

function QuilError(code, message) { const e = new Error(message); e.name = 'QuilError'; e.code = code; return e; }

/** Carrega os módulos com um "Linux" de mentira: execs é a lista do que foi pedido; reply decide a saída. */
function load({ backend = 'termux-internal', packages = backend === 'quil' ? 'apk' : 'dpkg', reply = () => ({ ok: true, exitCode: 0, stdout: '', stderr: '' }) } = {}) {
  const execs = [], calls = [];
  const ext = {
    packages: {
      install: async (names, o) => { execs.push({ install: names, o }); return { ok: true, stdout: '', stderr: '' }; },
      lock: async () => ({ format: 'quil-apk-lock/1', packages: [] }),
      restore: async () => ({}),
    },
    linux: {
      exec: async (script, o) => { execs.push({ script, o }); return reply(script, o || {}); },
      workspace: async () => '/w',
      writeFile: async () => ({ bytes: 0 }),
    },
  };
  const quilTest = {};
  const fn = new Function('ext', 'QuilError', 'myAppId', 'linuxChoice', 'call', 'failIfError', 'randomToken', '__quilTest', 'crypto', 'fetch', 'TextEncoder', CODE);
  fn(ext, QuilError, async () => 'app1', async () => ({ backend, packages }),
    async (m, p) => { calls.push({ m, p }); return { confirmed: true }; },
    (r) => { if (!r.ok) throw QuilError('exit_nonzero', 'falhou'); return r; },
    () => 'tok', quilTest, webcrypto, async () => ({ ok: false }), TextEncoder);
  return { ext, DEPS: quilTest.deps, execs, calls };
}

const lockOf = (entries, extra = {}) => ({ format: 'quil-lock/2', engine: { kind: 'termux-internal', arch: 'x86_64', pythonAbi: 'cp314', pythonPlatform: 'android-24-x86_64' }, entries, ...extra });
const wheel = (name, version, pure = true) => ({ manager: 'pip', name, version, artifact: { file: `${name}-${version}-py3-none-any.whl`, sha256: 'a'.repeat(64), pure } });

test('licenças: normalização e classes', () => {
  const { DEPS } = load();
  const cls = (s) => DEPS.normalizeLicense(s).class;
  assert.equal(cls('MIT'), 'permissive');
  assert.equal(DEPS.normalizeLicense('MIT License').ids[0], 'MIT');
  assert.equal(cls('Apache-2.0'), 'permissive');
  assert.equal(cls('Apache Software License'), 'permissive');
  assert.equal(cls('BSD-3-Clause'), 'permissive');
  assert.equal(cls('Python Software Foundation License'), 'permissive');
  assert.equal(cls('GPL-3.0'), 'strong-copyleft');
  assert.equal(cls('GPL-2.0-or-later'), 'strong-copyleft');
  assert.equal(cls('LGPL-2.1-or-later'), 'weak-copyleft');
  assert.equal(cls('MPL-2.0'), 'weak-copyleft');
  assert.equal(cls('AGPL-3.0-only'), 'network-copyleft');
  assert.equal(cls('GPL-3.0 WITH GCC-exception-3.1'), 'weak-copyleft');
  assert.equal(cls('Apache-2.0 WITH LLVM-exception'), 'permissive');
  assert.equal(cls('bzip2-1.0.6'), 'permissive');
  assert.equal(cls('curl'), 'permissive');
  assert.equal(cls('Unlicense'), 'public-domain');
  assert.equal(cls(''), 'unknown');
  assert.equal(cls('Proprietary'), 'unknown');
  assert.equal(cls('LicenseRef-Algo'), 'unknown');
  // OR: o licenciado escolhe a mais permissiva; AND: valem todas, a mais restritiva manda
  assert.equal(cls('Apache-2.0 OR GPL-3.0'), 'permissive');
  assert.equal(cls('MIT AND GPL-3.0-or-later'), 'strong-copyleft');
  assert.equal(cls('MPL-2.0 AND (Apache-2.0 OR MIT)'), 'weak-copyleft');
  assert.equal(cls('(MIT OR Apache-2.0) AND BSD-3-Clause'), 'permissive');
  assert.equal(cls('GPLv3+'), 'strong-copyleft');
  assert.equal(cls('x'.repeat(400)), 'unknown');
});

test('digest do lock: estável na ordem das chaves e sensível a qualquer mudança', async () => {
  const { DEPS } = load();
  const a = lockOf([wheel('six', '1.16.0')]);
  const b = { entries: a.entries, engine: a.engine, format: a.format };
  const da = await DEPS.lockDigest(a);
  assert.match(da, /^sha256:[0-9a-f]{64}$/);
  assert.equal(da, await DEPS.lockDigest(b));
  const c = lockOf([wheel('six', '1.17.0')]);
  assert.notEqual(da, await DEPS.lockDigest(c));
  // campos que não fazem parte do corpo (createdAt, digest, warnings) não mudam o digest
  assert.equal(da, await DEPS.lockDigest({ ...a, createdAt: 'x', digest: 'y', warnings: [1] }));
});

test('validateLock recusa formatos e entradas inválidas', () => {
  const { DEPS } = load();
  assert.match(DEPS.validateLock(null), /objeto/);
  assert.match(DEPS.validateLock({ format: 'outro', entries: [], engine: {} }), /formato/);
  assert.match(DEPS.validateLock({ format: 'quil-lock/2', entries: [] }), /engine/);
  assert.match(DEPS.validateLock(lockOf([{ manager: 'gem', name: 'x', version: '1' }])), /gerenciador/);
  assert.match(DEPS.validateLock(lockOf([{ manager: 'pip', name: 'x', version: '1', artifact: { file: 'x.whl', sha256: 'zz' } }])), /artifact/);
  assert.match(DEPS.validateLock(lockOf([{ manager: 'pip', name: 'x', version: '1', artifact: { file: '../x.whl', sha256: 'a'.repeat(64) } }])), /artifact/);
  assert.match(DEPS.validateLock(lockOf([{ manager: 'npm', name: 'x', version: '1', integrity: 'md5-abc' }])), /integrity/);
  assert.match(DEPS.validateLock(lockOf([{ manager: 'npm', name: 'x', version: '1', integrity: 'sha512-abc=' }])), /package/);
  assert.equal(DEPS.validateLock(lockOf([wheel('six', '1.16.0')])), null);
});

test('compatibilidade: motor, arquitetura, ABI e plataforma', () => {
  const { DEPS } = load();
  const now = { kind: 'termux-internal', libc: 'bionic', arch: 'x86_64', pythonAbi: 'cp314', pythonPlatform: 'android-24-x86_64', nodePlatform: 'android', nodeArch: 'x64' };
  const codes = (lock, n = now) => DEPS.compatProblems(lock, n).map((p) => p.code);
  assert.deepEqual(codes(lockOf([wheel('six', '1.16.0')])), []);
  assert.deepEqual(codes(lockOf([{ manager: 'apk', name: 'curl', version: '8-r0' }])), ['engine_mismatch']);
  assert.deepEqual(codes(lockOf([{ manager: 'pkg', name: 'lua54', version: '5.4.9', arch: 'aarch64' }])), ['abi_mismatch']);
  assert.deepEqual(codes(lockOf([{ manager: 'pkg', name: 'lua54', version: '5.4.9', arch: 'x86_64' }])), []);
  assert.deepEqual(codes(lockOf([{ manager: 'pkg', name: 'x', version: '1', arch: 'all' }])), []);
  // roda compilada: precisa do mesmo Python (ABI) e da mesma plataforma; roda pura passa em qualquer um
  const native = { manager: 'pip', name: 'numpy', version: '2', artifact: { file: 'numpy-2-cp314-cp314-android_24_x86_64.whl', sha256: 'a'.repeat(64), pure: false } };
  assert.deepEqual(codes(lockOf([native])), []);
  assert.deepEqual(codes(lockOf([native]), { ...now, pythonAbi: 'cp313' }), ['abi_mismatch']);
  assert.deepEqual(codes(lockOf([native]), { ...now, pythonPlatform: 'android-24-aarch64' }), ['abi_mismatch']);
  assert.deepEqual(codes(lockOf([wheel('six', '1.16.0')]), { ...now, pythonAbi: 'cp313' }), []);
  assert.deepEqual(codes(lockOf([{ manager: 'pip', name: 'x', version: '1' }])), ['build_blocked']);
  // npm: os/cpu declarados pelo pacote
  assert.deepEqual(codes(lockOf([{ manager: 'npm', name: 'fsevents', version: '2', os: ['darwin'] }], { npm: { packageJson: {}, packageLock: {} } })), ['abi_mismatch']);
  assert.deepEqual(codes(lockOf([{ manager: 'npm', name: 'x', version: '2', cpu: ['arm64'] }], { npm: { packageJson: {}, packageLock: {} } })), ['abi_mismatch']);
  assert.deepEqual(codes(lockOf([{ manager: 'npm', name: 'x', version: '2', os: ['android', 'linux'], cpu: ['x64'] }], { npm: { packageJson: {}, packageLock: {} } })), []);
  // Alpine (máquina virtual ou Linux do Quil): pacote do ambiente antigo do Termux é recusado e o da Alpine passa
  for (const kind of ['quil', 'termux-internal']) {
    assert.deepEqual(codes(lockOf([{ manager: 'pkg', name: 'x', version: '1' }]), { ...now, kind, libc: 'musl' }), ['engine_mismatch']);
    assert.deepEqual(codes(lockOf([{ manager: 'apk', name: 'curl', version: '8-r0', arch: 'x86_64' }]), { ...now, kind, libc: 'musl' }), []);
  }
});

test('política de licença', () => {
  const { DEPS } = load();
  const lock = { entries: [{ manager: 'pip', name: 'a', version: '1', license: 'GPL-3.0' }, { manager: 'pip', name: 'b', version: '1', license: 'MIT' }, { manager: 'npm', name: 'c', version: '1', license: '' }] };
  assert.deepEqual(DEPS.licensePolicyProblems(lock, null), []);
  assert.deepEqual(DEPS.licensePolicyProblems(lock, { deny: ['strong-copyleft'] }).map((p) => p.name), ['a']);
  assert.deepEqual(DEPS.licensePolicyProblems(lock, { deny: ['GPL-3.0'] }).map((p) => p.name), ['a']);
  assert.deepEqual(DEPS.licensePolicyProblems(lock, { allowUnknown: false }).map((p) => p.name), ['c']);
});

test('leitura das saídas dos scripts', () => {
  const { DEPS } = load();
  assert.deepEqual(DEPS.parseJson('aviso\n{"a":1}\n', 'x'), { a: 1 });
  assert.throws(() => DEPS.parseJson('nada', 'x'), /saída inesperada/);
  const dpkg = DEPS.parseDpkg('#base\thttps://r.example/apt/main\nlua54\t5.4.9\tx86_64\t300\t1\t' + 'b'.repeat(64) + '\tpool/main/l/lua54/l.deb\t1000\tMIT\ttexto\tapp\nbash\t5.3\tx86_64\t9\t0\t\t\t0\tGPL-3.0\tsymlink\tbootstrap\nruim\n');
  assert.equal(dpkg.base, 'https://r.example/apt/main');
  assert.equal(dpkg.rows.length, 2);
  assert.deepEqual([dpkg.rows[0].name, dpkg.rows[0].direct, dpkg.rows[0].layer, dpkg.rows[0].license], ['lua54', true, 'app', 'MIT']);
  assert.equal(dpkg.rows[1].sha256, null);
  const pip = DEPS.parsePipCheck('requests 2.0 requires urllib3, which is not installed.\nfoo 1.0 has requirement bar>=2, but you have bar 1.0.\nNo broken requirements found.');
  assert.deepEqual(pip.map((p) => p.kind), ['missing', 'version']);
  assert.equal(pip[1].installed, 'bar 1.0');
  const s = DEPS.sections('##pip\nlinha\nrc=1\n##npm\nrc=skip\n##dpkg\nrc=0\n');
  assert.deepEqual([s.pip.rc, s.npm.rc, s.dpkg.rc, s.pip.text], ['1', 'skip', '0', 'linha']);
  assert.deepEqual(DEPS.parseNpmProblems('{"problems":["missing: a@1.0.0, required by b@1","invalid: c@2"]}').map((p) => p.kind), ['missing', 'invalid']);
});

const ENGINE_JSON = JSON.stringify({ kind: 'termux-internal', os: 'android', libc: 'bionic', arch: 'x86_64', machine: 'x86_64', python: '3.14.10', pythonAbi: 'cp314', pythonPlatform: 'android-24-x86_64', node: 'v24', nodePlatform: 'android', nodeArch: 'x64' });
const fakeReply = (script, o) => {
  const args = (o.args || []).join('\n');
  if (script.includes('uname -m')) return { ok: true, exitCode: 0, stdout: ENGINE_JSON + '\n', stderr: '' };
  if (args.includes('PIP_COLLECT_MARK') || script.includes('venv/bin/python') && script.includes('exec "$V" -I -c "$2"')) {
    return { ok: true, exitCode: 0, stderr: '', stdout: JSON.stringify({ python: '3.14.10', abi: 'cp314', platform: 'android-24-x86_64', packages: [
      { name: 'six', version: '1.16.0', license: 'MIT', requires: [], tags: ['py2-none-any', 'py3-none-any'], pure: true, direct: true, base: false },
      { name: 'pip', version: '26.2.2', license: 'MIT', requires: [], tags: ['py3-none-any'], pure: true, direct: false, base: true }] }) + '\n' };
  }
  if (script.includes('exec node -e')) {
    return { ok: true, exitCode: 0, stderr: '', stdout: JSON.stringify({ node: 'v24', platform: 'android', arch: 'x64', lockfileVersion: 3, hasLock: true, hasPackageJson: true, packages: [
      { name: 'is-number', version: '7.0.0', path: 'node_modules/is-number', resolved: 'https://registry.npmjs.org/is-number/-/is-number-7.0.0.tgz', integrity: 'sha512-AAAA', license: 'MIT', installScript: false, os: null, cpu: null, dev: false, optional: false, direct: true }],
      packageJson: { dependencies: { 'is-number': '^7.0.0' } }, packageLock: { lockfileVersion: 3, packages: {} } }) + '\n' };
  }
  if (script.includes('dpkg-query')) {
    return { ok: true, exitCode: 0, stderr: '', stdout: '#base\thttps://r.example/apt/\nlua54\t5.4.9\tx86_64\t300\t1\t' + 'b'.repeat(64) + '\tpool/l.deb\t1000\tMIT\ttexto\tapp\nbash\t5.3\tx86_64\t9\t1\t\t\t0\tGPL-3.0\tsymlink\tbootstrap\n' };
  }
  return { ok: true, exitCode: 0, stdout: '', stderr: '' };
};

test('inventário junta pip, npm e pkg com versões, licenças e camadas', async () => {
  const { ext } = load({ reply: fakeReply });
  const inv = await ext.packages.inventory();
  assert.equal(inv.format, 'quil-inventory/1');
  assert.equal(inv.app, 'app1');
  assert.deepEqual(inv.totals, { all: 5, pip: 2, npm: 1, pkg: 2, apk: 0 });
  const by = (m, n) => inv.entries.find((e) => e.manager === m && e.name === n);
  assert.equal(by('pip', 'six').version, '1.16.0');
  assert.equal(by('pip', 'six').licenseClass, 'permissive');
  assert.equal(by('pip', 'pip').base, true);
  assert.equal(by('npm', 'is-number').integrity, 'sha512-AAAA');
  assert.equal(by('pkg', 'lua54').layer, 'app');
  assert.equal(by('pkg', 'bash').layer, 'bootstrap');
  assert.equal(by('pkg', 'bash').licenseClass, 'strong-copyleft');
  assert.equal(by('pkg', 'lua54').origin, 'https://r.example/apt/pool/l.deb');
  // ordem estável: gerenciador, nome, versão
  assert.deepEqual(inv.entries.map((e) => e.manager + ':' + e.name), ['npm:is-number', 'pip:pip', 'pip:six', 'pkg:bash', 'pkg:lua54']);
});

test('inventário do Linux do Quil (Alpine) separa o que veio pronto do que o app instalou', async () => {
  const apk = 'curl musl\n##\nP:curl\nV:8.1-r0\nA:x86_64\nL:curl\nI:2048\n\nP:musl\nV:1.2.5-r9\nA:x86_64\nL:MIT\nI:1024\n##\nmusl\t1.2.5-r9\n';
  const { ext } = load({ packages: 'apk', reply: (s, o) => /apk\/world/.test(s) ? { ok: true, exitCode: 0, stdout: apk, stderr: '' } : fakeReply(s, o) });
  const inv = await ext.packages.inventory({ managers: ['apk'] });
  assert.deepEqual(inv.entries.map((e) => [e.manager, e.name, e.version, e.layer, e.direct]), [['apk', 'curl', '8.1-r0', 'app', true], ['apk', 'musl', '1.2.5-r9', 'base', true]]);
});

test('restore recusa antes de mexer em qualquer coisa', async () => {
  const { ext, execs, calls } = load({ reply: fakeReply });
  const touched = () => execs.filter((x) => x.script && /restore_|npm ci|pip install|rm -rf/.test(x.script)).length + execs.filter((x) => x.install).length;
  // 1) digest adulterado
  const good = lockOf([wheel('six', '1.16.0')]);
  good.digest = await load().DEPS.lockDigest(good);
  const tampered = JSON.parse(JSON.stringify(good)); tampered.entries[0].version = '9.9.9';
  await assert.rejects(ext.packages.restore(tampered), (e) => e.code === 'lock_tampered');
  // 2) lock sem formato
  await assert.rejects(ext.packages.restore({ format: 'x' }), (e) => e.code === 'lock_invalid');
  // 3) motor diferente
  const apkLock = lockOf([{ manager: 'apk', name: 'curl', version: '8-r0' }]);
  await assert.rejects(ext.packages.restore(apkLock), (e) => e.code === 'engine_mismatch');
  // 4) ABI de roda compilada
  const native = { manager: 'pip', name: 'numpy', version: '2', artifact: { file: 'numpy-2-cp313-cp313-android_24_x86_64.whl', sha256: 'a'.repeat(64), pure: false } };
  const lock4 = lockOf([native]); lock4.engine.pythonAbi = 'cp313';
  await assert.rejects(ext.packages.restore(lock4), (e) => e.code === 'abi_mismatch');
  // 5) política de licença (a roda precisa declarar a licença para a política valer)
  const licensed = lockOf([{ ...wheel('six', '1.16.0'), license: 'MIT' }]);
  await assert.rejects(ext.packages.restore(licensed, { policy: { deny: ['permissive'] } }), (e) => e.code === 'license_denied');
  assert.equal(touched(), 0, 'nada pode ter sido alterado nas recusas');
  assert.equal(calls.length, 0, 'sem confirmação ao usuário quando a recusa vem antes');
});

test('restore em modo dryRun devolve o plano sem executar', async () => {
  const { ext, execs, calls } = load({ reply: fakeReply });
  const lock = lockOf([wheel('six', '1.16.0'), { manager: 'npm', name: 'is-number', version: '7.0.0', installScript: true, integrity: 'sha512-AAAA' }], { npm: { packageJson: { dependencies: {} }, packageLock: { lockfileVersion: 3 } } });
  const r = await ext.packages.restore(lock, { dryRun: true, offline: true });
  assert.equal(r.ok, true);
  assert.equal(r.dryRun, true);
  assert.deepEqual(r.plan.counts, { pip: 1, npm: 1, pkg: 0, apk: 0 });
  assert.deepEqual(r.plan.scriptsSkipped, ['is-number']);
  assert.equal(r.plan.offline, true);
  assert.equal(calls.length, 0);
  assert.equal(execs.filter((x) => x.script && /restore_/.test(x.script)).length, 0);
});

test('lock antigo (quil-apk-lock/1) e opção legacy continuam aceitos', async () => {
  const { ext, execs } = load({ reply: fakeReply, backend: 'quil' });
  await ext.packages.restore({ format: 'quil-apk-lock/1', packages: [{ name: 'curl', version: '8.1-r0' }] });
  assert.deepEqual(execs.find((x) => x.install).install, ['curl=8.1-r0']);
  assert.deepEqual(await ext.packages.lock({ legacy: true }), { format: 'quil-apk-lock/1', packages: [] });
});

test('motor desconhecido (Termux externo) é recusado com mensagem clara', async () => {
  const { ext } = load({ backend: 'termux' });
  await assert.rejects(ext.packages.inventory(), (e) => e.code === 'unsupported');
});

test('assinaturas: saída do npm audit signatures e do índice assinado do apt/apk', async () => {
  const { DEPS, ext } = load({
    reply: () => ({
      ok: true, exitCode: 0, stderr: '',
      stdout: '##npm\naudited 2 packages in 1s\n\n2 packages have verified registry signatures\nrc=0\n##apt\ninrelease=1\ninsecure=0\nkeys=2\nrc=0\n##apk\nrc=skip\n',
    }),
  });
  const ok = DEPS.parseNpmSignatures({ rc: '0', text: 'audited 2 packages in 1s\n\n2 packages have verified registry signatures' });
  assert.deepEqual([ok.status, ok.verified, ok.audited, ok.invalid], ['verified', 2, 2, 0]);
  const bad = DEPS.parseNpmSignatures({ rc: '1', text: 'audited 3 packages in 2s\n\n1 package has an invalid registry signature:\n\n  x@1.0.0 (https://registry.npmjs.org/x/-/x-1.0.0.tgz)\n\n2 packages have verified registry signatures' });
  assert.deepEqual([bad.status, bad.invalid, bad.verified], ['invalid', 1, 2]);
  assert.equal(DEPS.parseNpmSignatures({ rc: '1', text: 'npm error code ENOTFOUND\nnpm error network request failed' }).status, 'unavailable');
  assert.equal(DEPS.parseNpmSignatures({ rc: 'skip', text: '' }).status, 'absent');
  assert.equal(DEPS.parseNpmSignatures({ rc: '0', text: 'audited 1 package in 0s\n\n1 package has a missing registry signature' }).status, 'unsigned');
  const apt = DEPS.parseSystemSignatures({ rc: '0', text: 'inrelease=1\ninsecure=0\nkeys=2' }, 'apt');
  assert.deepEqual([apt.status, apt.signedIndexes, apt.keys], ['signed-index', 1, 2]);
  assert.equal(DEPS.parseSystemSignatures({ rc: '0', text: 'inrelease=1\ninsecure=1\nkeys=2' }, 'apt').status, 'insecure');
  assert.equal(DEPS.parseSystemSignatures({ rc: '0', text: 'keys=0\nuntrusted=0' }, 'apk').status, 'unknown');
  assert.equal(DEPS.parseSystemSignatures({ rc: 'skip', text: '' }, 'apk').status, 'absent');
  const r = await ext.packages.signatures();
  assert.equal(r.ok, true);
  assert.equal(r.npm.status, 'verified');
  assert.equal(r.pkg.status, 'signed-index');
  assert.equal(r.pip.status, 'unavailable');
  assert.equal(r.apk, undefined);
});
