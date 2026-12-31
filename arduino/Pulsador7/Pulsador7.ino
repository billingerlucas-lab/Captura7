// Pulsador7: recibe órdenes del teléfono por USB y aprieta el botón con un motor.
// Velocidad serie: 115200.
//
// Órdenes (una por línea):
//   P<ms>  -> presionar dentro de <ms> milisegundos (la app lo manda poco antes del 7.000)
//   T      -> presionar ahora (prueba)
//   C      -> cancelar una presión programada
//
// Conexiones (cambiá los números si usás otros pines):
//   Servo (por ejemplo SG90): señal al pin 9, rojo a 5V, marrón/negro a GND.
//   Solenoide o motor con relé/transistor: entrada al pin 7 (se pone en HIGH mientras presiona).
//   El LED de la placa (pin 13) se prende en cada presión.

#include <Servo.h>

const int PIN_SERVO = 9;
const int PIN_SALIDA = 7;
const int PIN_LED = 13;

const int ANGULO_REPOSO = 0;      // posición del brazo sin apretar
const int ANGULO_PRESION = 35;    // posición del brazo apretando el botón (ajustalo)
const unsigned long DURACION_PRESION_MS = 150;

Servo servo;
String linea;
bool programado = false;
unsigned long disparoMicros = 0;
bool presionando = false;
unsigned long soltarMillis = 0;

void setup() {
  Serial.begin(115200);
  servo.attach(PIN_SERVO);
  servo.write(ANGULO_REPOSO);
  pinMode(PIN_SALIDA, OUTPUT);
  pinMode(PIN_LED, OUTPUT);
  digitalWrite(PIN_SALIDA, LOW);
  digitalWrite(PIN_LED, LOW);
  Serial.println("LISTO");
}

void presionar() {
  servo.write(ANGULO_PRESION);
  digitalWrite(PIN_SALIDA, HIGH);
  digitalWrite(PIN_LED, HIGH);
  presionando = true;
  soltarMillis = millis() + DURACION_PRESION_MS;
  Serial.println("PRESIONADO");
}

void soltar() {
  servo.write(ANGULO_REPOSO);
  digitalWrite(PIN_SALIDA, LOW);
  digitalWrite(PIN_LED, LOW);
  presionando = false;
}

void atender(const String &orden) {
  if (orden.length() == 0) return;
  char c = orden.charAt(0);
  if (c == 'P') {
    long ms = orden.substring(1).toInt();
    if (ms < 0) ms = 0;
    disparoMicros = micros() + (unsigned long)ms * 1000UL;
    programado = true;
    Serial.print("PROGRAMADO ");
    Serial.println(ms);
  } else if (c == 'T') {
    programado = false;
    presionar();
  } else if (c == 'C') {
    programado = false;
    Serial.println("CANCELADO");
  }
}

void loop() {
  while (Serial.available()) {
    char c = (char)Serial.read();
    if (c == '\n' || c == '\r') {
      atender(linea);
      linea = "";
    } else if (linea.length() < 20) {
      linea += c;
    }
  }
  if (programado && (long)(micros() - disparoMicros) >= 0) {
    programado = false;
    presionar();
  }
  if (presionando && (long)(millis() - soltarMillis) >= 0) {
    soltar();
  }
}
