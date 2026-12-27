# USB, serial e Modbus (`usb`) — não validado em hardware nesta versão

## Serial (Arduino, ESP32, adaptadores)
```js
const portas = await Quil.serial.list();               // cdc, ftdi, cp210x, ch34x
if (!portas.length) return aviso('Ligue o cabo (OTG) e toque em atualizar');
const p = await Quil.serial.open(portas[0].name, { baudRate: 115200 });   // o Android pede autorização
p.onLine(linha => log(linha));
await p.write('LED ON\n');
await p.setSignals({ dtr: false, rts: true });  await p.setSignals({ dtr: false, rts: false });  // reset de ESP32
await p.close();
```
## Modbus RTU
```js
const mb = Quil.serial.modbus(p, { timeout: 800 });
const [temp, umid] = await mb.readHoldingRegisters(1, 0x0000, 2);
await mb.writeSingleRegister(1, 0x0010, 50);
```
## USB genérico
```js
const [dev] = await Quil.usb.list();
const u = await Quil.usb.open(dev.name);
await u.claim(0);
const resposta = await u.controlTransfer({ requestType: 0x80, request: 6, value: 0x0100, index: 0, length: 18 });  // descritor
await u.transferOut(0x01, bytes);  const entrada = await u.transferIn(0x81, 512, 2000);
await Quil.usb.watch((ev, d) => atualizar(ev, d));
```
Transferências isócronas (áudio/vídeo USB) não são suportadas.
