// Eco serial para o app "Diagnóstico de hardware" do Quil: pela USB (115200) e, no ESP32 clássico, também pelo
// Bluetooth serial (SPP) com o nome QuilSPP. Cada linha recebida volta como "eco:<linha>".
// ATENÇÃO: este programa ainda NÃO foi compilado nem testado numa placa.
#include <Arduino.h>

#if defined(CONFIG_BT_SPP_ENABLED)
#include <BluetoothSerial.h>
BluetoothSerial bt;
#define HAS_SPP 1
#endif

static void pump(Stream &stream, String &line) {
  while (stream.available()) {
    char ch = (char)stream.read();
    if (ch == '\n') {
      stream.print("eco:");
      stream.println(line);
      line = "";
    } else if (ch != '\r' && line.length() < 200) {
      line += ch;
    }
  }
}

String usbLine;
#ifdef HAS_SPP
String btLine;
#endif

void setup() {
  Serial.begin(115200);
#ifdef HAS_SPP
  bt.begin("QuilSPP");
#endif
  Serial.println("pronto");
}

void loop() {
  pump(Serial, usbLine);
#ifdef HAS_SPP
  pump(bt, btLine);
#endif
  delay(2);
}
