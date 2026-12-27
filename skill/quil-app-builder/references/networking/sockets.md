# WebSocket, TCP/TLS, UDP, multicast, MQTT, descoberta

```js
const ws = await Quil.ws.connect('wss://exemplo.com/s', { headers: { authorization: 'Bearer ' + token } });
ws.on('message', ev => console.log(ev.data));  await ws.send('oi');  await ws.close();

const c = await Quil.tcp.connect('192.168.0.50', 9100);          // impressora, equipamentos
const s = await Quil.tcp.connect('exemplo.com', 993, { tls: true });   // cadeia e nome conferidos
const dev = await Quil.tcp.connect('192.168.0.9', 8443, { tls: true, pinnedSha256: fingerprint }); // certificado próprio
c.on('data', bytes => {});  c.on('close', () => {});

const u = await Quil.udp.open({ broadcast: true });
await u.broadcast(9, magicPacket);                                 // Wake-on-LAN
const m = await Quil.udp.open({ port: 5353, group: '224.0.0.251' });  // multicast
await Quil.net.info();                                             // IPs deste aparelho
```
## MQTT 3.1.1
```js
const mq = await Quil.mqtt.connect({ host: '192.168.0.10', username, password });
mq.on('message', m => atualizar(m.topic, m.text));
await mq.subscribe('casa/+/estado', 1);
await mq.publish('casa/sala/comando', { ligar: true }, { qos: 1 });
mq.on('close', reconectar);
```
## mDNS / DNS-SD
```js
const b = await Quil.discovery.browse('_http._tcp', (ev, s) => { if (ev === 'found') add(s.name, s.host, s.port); });
const a = await Quil.discovery.advertise({ type: '_meuapp._tcp', port: srv.port, name: 'Estoque' });
```
Limites: 60 conexões novas/10 s; TCP/UDP não alcançam o próprio aparelho sem `network.loopback`; ICMP (ping) não existe
(no Linux do Quil: `ping`).
