// Qual motor abre cada programa: a ordem de motoresPara, sem aparelho.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const fonte = readFileSync(new URL('../../app/src/main/assets/runtimes/abridor/programas.js', import.meta.url), 'utf8');
const trecho = (de, ate) => fonte.slice(fonte.indexOf(de), fonte.indexOf(ate));
const { motoresPara } = await import('data:text/javascript,' + encodeURIComponent(trecho('const instalador =', '/** 32 ou 64') + trecho('export function motoresPara', 'const APIS =')));
const exe = (lang, extra = {}) => ({ kind: 'windows', path: 'a.exe', lang, details: {}, ...extra }), lote = (chama) => ({ kind: 'batch', path: 'i.bat', details: {}, chama });

test('programa comum abre no motor leve; com DirectX, no que traduz o código', () => {
    assert.equal(motoresPara(exe('x86'), null)[0], 'windows-leve');
    assert.equal(motoresPara(exe('x86'), { api: 'd3d9' })[0], 'windows');
});
test('64 bits, .NET, instalador e Direct3D 11 vão para o Windows completo', () => {
    for (const l of ['x64', 'net', 'arm64']) assert.deepEqual(motoresPara(exe(l), null), ['linux']);
    assert.equal(motoresPara(exe('x86', { path: 'instala.msi' }), null)[0], 'linux');
    assert.equal(motoresPara(exe('x86'), { api: 'd3d11' })[0], 'linux');
});
test('um .bat segue o programa que ele chama', () => {
    assert.equal(motoresPara(lote('windows'), null, [exe('x86')])[0], 'windows-leve');
    assert.deepEqual(motoresPara(lote('windows'), null, [exe('x64')]), ['linux']);
    assert.equal(motoresPara(lote('dos'), null, [{ kind: 'dos', path: 'JOGO.COM' }])[0], 'dos');
    assert.equal(motoresPara(lote('dos'), null, [{ kind: 'dos', path: 'JOGO.COM' }, exe('x64')])[0], 'dos');
});

const { marcapasso } = await import('data:text/javascript,' + encodeURIComponent(trecho('export function marcapasso', 'const PADRAO_AJUSTES')));
const espera = (ms) => new Promise((r) => setTimeout(r, ms));

test('o limite de quadros do perfil segura o desenho, o último quadro sempre aparece e nada fica preso na memória', async () => {
    const m = marcapasso(20), vistos = []; let descartados = 0, n = 0; const t0 = performance.now();
    const quadro = () => { const i = ++n; m(Object.assign(() => vistos.push(i), { descartar: () => { descartados++; } })); };
    while (performance.now() - t0 < 500) { quadro(); await espera(4); }
    await espera(80);
    assert.ok(vistos.length >= 8 && vistos.length <= 13, `desenhou ${vistos.length} em 0,5 s com limite de 20 por segundo`);
    assert.equal(vistos.at(-1), n); assert.equal(vistos.length + descartados, n);
});
test('sem limite, ou quando o limite cai com o programa aberto, cada quadro passa na hora', () => {
    const m = marcapasso(0); let v = 0; for (let i = 0; i < 50; i++) m(() => v++); assert.equal(v, 50);
    m.fps = 10; for (let i = 0; i < 50; i++) m(() => v++); assert.equal(v, 51); m.fps = 0; m(() => v++); assert.equal(v, 52);
});
