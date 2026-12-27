# Validação em aparelho físico

O emulador não tem USB host nem NFC. Este kit serve para validar num celular real.

## O que já foi testado no emulador (sem aparelho físico)

| Recurso | Como | Resultado |
|---|---|---|
| Bluetooth LE | periférico virtual `tools/ble_periferico.py` | busca, conexão, MTU, descoberta, leitura, notificação, escrita com e sem resposta, RSSI, desconexão: passou |
| MIDI | instrumento virtual da versão de teste | listar, abrir, enviar e receber: passou |
| Bluetooth clássico (serial) | — | não testado |
| USB e serial | — | não testado (o emulador não tem USB host) |
| NFC | — | não testado (o emulador não tem NFC) |

## Passos no celular

1. Instale o APK do Quil e importe `diagnostico-hardware.html`.
2. BLE: grave `esp32-quil-ble` num ESP32 (Arduino IDE, placa ESP32), ligue-o e toque em **Procurar** → QuilBLE.
3. USB: grave `esp32-quil-serial`, ligue a placa ao celular com um cabo OTG, toque em **Listar USB** → porta serial.
4. Bluetooth clássico: com o mesmo programa num ESP32 original, pareie "QuilSPP" nas configurações do Android e toque em
   **Listar pareados**.
5. NFC: use uma etiqueta NTAG regravável (a escrita apaga o conteúdo).
6. MIDI: ligue um teclado e toque em **Listar MIDI**.
7. Toque em **Copiar relatório** e guarde o texto.

Os programas `.ino` **não foram compilados nem testados**: se o compilador reclamar, o erro indica a diferença de versão
do core arduino-esp32.
