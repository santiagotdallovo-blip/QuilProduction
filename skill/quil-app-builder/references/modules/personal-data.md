# Localização, contatos e calendário

## Localização (`location`)
```js
const p = await Quil.location.get({ accuracy: 'fine', timeout: 20000 });   // {latitude, longitude, accuracy, ...}
const trilha = [];
const w = await Quil.location.watch({ interval: 2000, minDistance: 5 }, pos => trilha.push(pos));
await w.stop();
await Quil.fs.writeText('trilha.gpx', Quil.location.toGpx(trilha, 'caminhada'));
await Quil.location.geofence({ latitude: -23.55, longitude: -46.63, radius: 150 },
  { onEnter: () => Quil.notifications.show({ title: 'Chegou' }) });
```
Só com o app aberto (ou mantido por `background`); `navigator.geolocation` também funciona. Mapas: Leaflet/MapLibre
(online com `network.internet`; offline com tiles no pacote ou em `Quil.fs`).

## Contatos (`contacts.read`, `contacts.write`)
```js
const { contacts } = await Quil.contacts.list({ query: 'ana', limit: 50 });
const escolhido = await Quil.contacts.pick('phone');                 // seletor do Android
await Quil.contacts.add({ name: 'Ana', phones: ['+55 11 90000-0000'] });
const vcf = Quil.contacts.toVCard(contacts);                          // exportar
const importados = Quil.contacts.parseVCard(await Quil.files.readText(info));
```

## Calendário (`calendar.read`, `calendar.write`)
```js
const cals = await Quil.calendar.list();
const cal = cals.find(c => c.writable) || await Quil.calendar.createCalendar('Meu app');
await Quil.calendar.create({ calendarId: cal.id, title: 'Consulta', start: new Date('2027-03-10T14:00'), end: new Date('2027-03-10T15:00'), reminderMinutes: 30 });
const semana = await Quil.calendar.events({ from: Date.now(), to: Date.now() + 7 * 864e5 });
await Quil.calendar.openEditor({ title: 'Reunião', start: Date.now() + 3600e3 });   // o usuário salva
```
Apagar compromisso pede confirmação ao usuário.

## GNSS: satélites, NMEA e medições brutas (`Quil.gnss`, V5)

Para apps de navegação, esportes, topografia e diagnóstico de GPS. Permissão `location` + localização PRECISA do
Android. Mantém o GPS ligado enquanto o canal estiver aberto (gasta bateria): pare com `stop()`.

```js
const info = await Quil.gnss.info();          // {hasGps, hardwareModel, hardwareYear, capabilities|null} — sem permissão
const w = await Quil.gnss.watch({
  onStatus: s => mostrar(s.inView, s.usedInFix, s.byConstellation),   // satélites: svid, constellation, cn0DbHz, elevation, azimuth
  onLocation: p => posicao(p),                                         // com verticalAccuracy, speedAccuracy, ageMs
  onFirstFix: d => log('primeira posição em', d.ttffMs, 'ms'),
  onNmea: n => nmea.push(n.message),                                  // opcional: liga o NMEA
}, { interval: 1000 });
// medições brutas (pseudodistância, portadora) só se o chip oferecer: w.measurements === false quando não
await w.stop();
```

Regras: nada é estimado pelo Quil — campo que o chip não fornece vem `null`. Não prometa precisão: mostre
`accuracy`/`verticalAccuracy` e a quantidade de satélites usados. `capabilities` só existe no Android 12+. Medido no
emulador (NMEA e posições); constelações, C/N0 e medições brutas variam por aparelho e não foram medidos em celular.

