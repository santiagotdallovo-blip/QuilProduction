# Bluetooth (`bluetooth`) — BLE testado com um periférico virtual; aparelhos reais e serial clássica não validados

```js
const s = await Quil.bluetooth.status();
if (!s.supported) return aviso('sem Bluetooth');
if (!s.enabled && !(await Quil.bluetooth.enable())) return;
const achados = new Map();
const busca = await Quil.bluetooth.scan({ mode: 'le', service: '180d', timeout: 10000 }, d => achados.set(d.address, d));
await busca.done;

const c = await Quil.bluetooth.connect(address);
c.services.forEach(s => console.log(s.uuid, s.characteristics.map(x => x.uuid + ' ' + x.properties)));
await c.requestMtu(247);
const bateria = (await c.read('180f', '2a19'))[0];
await c.subscribe('180d', '2a37', dados => bpm(dados[0] & 1 ? dados[1] | (dados[2] << 8) : dados[1]));
await c.write('6e400001-b5a3-f393-e0a9-e50e24dcca9e', '6e400002-b5a3-f393-e0a9-e50e24dcca9e', 'ping\n');   // Nordic UART
c.on('disconnect', () => reconectar());
await c.disconnect();
```
## Serial clássico (SPP): HC-05, impressoras, OBD-II, balanças
```js
const pareados = await Quil.bluetooth.paired();       // o pareamento é feito nas configurações do Android
const porta = await Quil.bluetooth.openSerial(address);
porta.on('data', b => buffer(b));  await porta.write('ATZ\r');  await porta.close();
```
Android 10/11: a busca exige localização ligada. O aparelho atua só como central (sem servidor GATT).
