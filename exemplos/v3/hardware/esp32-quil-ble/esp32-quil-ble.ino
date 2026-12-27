// Periférico BLE de teste para o app "Diagnóstico de hardware" do Quil (mesmos serviços de tools/ble_periferico.py).
// Placa: qualquer ESP32 com BLE. Core arduino-esp32 4.0.0 (a biblioteca "BLE" mudou de API nesta versão).
// Compilado para esp32:esp32:esp32 em 2026-11-28; ainda NÃO testado numa placa.
#include <Arduino.h>
#include <BLE.h>

static const BLEUUID SERVICE_UUID("12345678-1234-5678-1234-56789abcdef0");
static const BLEUUID WRITE_UUID("12345678-1234-5678-1234-56789abcdef1");
static const BLEUUID NOTIFY_UUID("12345678-1234-5678-1234-56789abcdef2");

BLECharacteristic echo;
BLECharacteristic battery;

void setup() {
  Serial.begin(115200);
  BTStatus status = BLE.begin("QuilBLE");
  if (!status) {
    Serial.printf("falha ao iniciar o BLE (%s)\n", status.toString());
    return;
  }
  BLE.setMTU(247);
  BLEServer server = BLE.createServer();
  server.onConnect([](BLEServer s, const BLEConnInfo &conn) { Serial.println("conectado"); });
  server.onDisconnect([](BLEServer s, const BLEConnInfo &conn, uint8_t reason) {
    Serial.println("desconectado");
    BLE.startAdvertising();
  });

  BLEService batteryService = server.createService(BLEUUID((uint16_t)0x180F));
  battery = batteryService.createCharacteristic(BLEUUID((uint16_t)0x2A19), BLEProperty::Read | BLEProperty::Notify, BLEPermission::ReadOpen);
  uint8_t level = 87;
  battery.setValue(&level, 1);

  BLEService service = server.createService(SERVICE_UUID);
  BLECharacteristic write = service.createCharacteristic(WRITE_UUID, BLEProperty::Write | BLEProperty::WriteNR, BLEPermission::WriteOpen);
  write.onWrite([](BLECharacteristic c, const BLEConnInfo &conn) {
    String reply = String("eco:") + c.getStringValue();
    Serial.println(reply);
    echo.setValue((const uint8_t *)reply.c_str(), reply.length());
    echo.notify();
  });
  echo = service.createCharacteristic(NOTIFY_UUID, BLEProperty::Notify, BLEPermission::ReadOpen);

  status = server.start();
  if (!status) {
    Serial.printf("falha ao iniciar o servidor (%s)\n", status.toString());
    return;
  }
  BLEAdvertising advertising = BLE.getAdvertising();
  advertising.addServiceUUID(BLEUUID((uint16_t)0x180F));
  status = advertising.start();
  Serial.println(status ? "anunciando QuilBLE" : "falha ao anunciar");
}

void loop() { delay(1000); }
