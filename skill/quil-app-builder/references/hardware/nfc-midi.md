# NFC e MIDI

## NFC (`nfc`) — não validado em hardware
Só etiquetas NDEF, com o app na tela. Cartões protegidos e elementos seguros não são acessíveis.
```js
const s = await Quil.nfc.status();  if (!s.enabled) return Quil.system.settings('nfc');
const leitor = await Quil.nfc.read(tag => mostrar(tag.id, tag.records.map(r => r.text || r.uri)));
await leitor.stop();
await Quil.nfc.write([{ uri: 'https://exemplo.com' }, { text: 'Mesa 4', lang: 'pt' }]);  // encoste a etiqueta
```
## MIDI (`midi`) — testado com instrumento virtual
```js
const lista = await Quil.midi.list();
const m = await Quil.midi.open(lista[0].id);
m.on('message', ([status, nota, vel]) => { if ((status & 0xf0) === 0x90 && vel) tocar(nota, vel); });
await m.noteOn(60, 100);  setTimeout(() => m.noteOff(60), 400);
await m.control(7, 90);  await m.send([0xf0, 0x7e, 0x7f, 0x06, 0x01, 0xf7]);       // SysEx
await Quil.midi.watch((ev, d) => atualizarLista());
await Quil.midi.open({ bluetooth: 'AA:BB:CC:DD:EE:FF' });                          // BLE MIDI (+ permissão bluetooth)
```
Síntese de áudio: Web Audio / Tone.js na página.
