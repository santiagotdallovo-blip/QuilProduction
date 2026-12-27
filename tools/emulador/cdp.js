// Avalia JavaScript dentro do WebView de um app aberto no Quil (build debug), pelo Chrome DevTools Protocol.
// Uso: node tools/emulador/cdp.js <arquivo-com-expressao.js> [filtro-de-url=.invalid] [timeoutMs=90000]
// A expressão pode devolver uma Promise; o resultado é impresso como JSON. PKG=... escolhe outro pacote.
const { execFileSync } = require('child_process');
const fs = require('fs');
const ADB = process.env.ADB || `${process.env.LOCALAPPDATA}/Android/Sdk/platform-tools/adb.exe`;
const adb = (...a) => execFileSync(ADB, a, { encoding: 'utf8', timeout: 30000 }).trim();

(async () => {
  const [, , exprFile, urlFilter = '.invalid', tmo = '90000'] = process.argv;
  const PKG = process.env.PKG || 'com.santiovox.quilproduction.debug';
  const pids = adb('shell', 'pidof', PKG).split(/\s+/).filter(Boolean);
  if (!pids.length) { console.log('APP NAO ESTA RODANDO'); process.exit(2); }
  adb('forward', 'tcp:9222', `localabstract:webview_devtools_remote_${pids[0]}`);
  const list = await (await fetch('http://127.0.0.1:9222/json')).json();
  const t = list.find((x) => x.type === 'page' && x.url.includes(urlFilter));
  if (!t) { console.log('SEM ALVO', JSON.stringify(list.map((x) => x.url))); process.exit(2); }
  const ws = new WebSocket(t.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  const expression = fs.readFileSync(exprFile, 'utf8');
  const timer = setTimeout(() => { console.log('TIMEOUT'); process.exit(3); }, Number(tmo));
  ws.onmessage = (m) => {
    const d = JSON.parse(m.data);
    if (d.id !== 1) return;
    clearTimeout(timer);
    if (d.result && d.result.exceptionDetails) console.log('EXCEPTION', JSON.stringify(d.result.exceptionDetails.exception || d.result.exceptionDetails));
    else console.log(JSON.stringify(d.result && d.result.result ? d.result.result.value : d, null, 2));
    ws.close(); process.exit(0);
  };
  ws.send(JSON.stringify({ id: 1, method: 'Runtime.evaluate', params: { expression, awaitPromise: true, returnByValue: true, timeout: Number(tmo) } }));
})().catch((e) => { console.log('ERRO', e.message); process.exit(1); });
