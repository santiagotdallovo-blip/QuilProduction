# Sensores

```js
const disponiveis = (await Quil.sensors.list()).map(s => s.type);
const w = await Quil.sensors.watch('accelerometer', { hz: 100 }, r => desenhar(r.x, r.y, r.z, r.t));
await w.stop();
```
Tipos: accelerometer, gyroscope, magnetometer, gravity, linear_acceleration, rotation_vector, game_rotation_vector,
geomagnetic_rotation_vector, light, proximity, pressure, humidity, temperature (`sensors`); heart_rate (`sensors.body`);
step_counter, step_detector (`sensors.activity`). `hz` 0,2–400; lotes até ~30/s; `r.t` em ms desde o boot.
`DeviceOrientationEvent` também funciona. Nem todo aparelho tem todos os sensores (`sensor_unavailable`).
