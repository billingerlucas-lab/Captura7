// Pulsador7: recibe órdenes del teléfono por USB y aprieta el botón con un motor.
// Velocidad serie: 115200.
//
// Órdenes (una por línea):
//   P<ms>  -> presionar dentro de <ms> milisegundos (la app lo manda poco antes del 7.000)
//   T      -> presionar ahora (prueba)
//   C      -> cancelar una presión programada
//
#include <Servo.h>

// ===================== CONFIGURACIÓN =====================
// Solo cambiá estos valores según el motor que uses. Podés dejar las dos opciones
// activas a la vez.
//
// Opción 1: servo (SG90, MG90S, MG996R...). Señal al pin, rojo a 5V, marrón/negro a GND.
//           Para servos grandes usá una fuente de 5V aparte (con GND común al Arduino).
const bool USAR_SERVO = true;
const int PIN_SERVO = 9;
const int ANGULO_REPOSO = 0;      // posición del brazo sin apretar
const int ANGULO_PRESION = 35;    // posición del brazo apretando el botón

// Opción 2: cualquier otro motor que se prenda y se apague: solenoide, motor de
//           continua, vibrador... SIEMPRE a través de un relé, un módulo driver
//           (L298N, L9110) o un transistor/MOSFET. Nunca directo al pin.
const bool USAR_SALIDA = true;
const int PIN_SALIDA = 7;
const bool SALIDA_ACTIVA_EN_ALTO = true;  // poné false si tu módulo de relé se activa con LOW

// Cuánto tiempo se mantiene apretado el botón
const unsigned long DURACION_PRESION_MS = 150;

const int PIN_LED = 13;  // LED de la placa: se prende en cada presión
// =========================================================

Servo servo;
String linea;
bool programado = false;
unsigned long disparoMicros = 0;
bool presionando = false;
unsigned long soltarMillis = 0;

void setup() {
  Serial.begin(115200);
  if (USAR_SERVO) {
    servo.attach(PIN_SERVO);
    servo.write(ANGULO_REPOSO);
  }
  if (USAR_SALIDA) {
    pinMode(PIN_SALIDA, OUTPUT);
    digitalWrite(PIN_SALIDA, SALIDA_ACTIVA_EN_ALTO ? LOW : HIGH);
  }
  pinMode(PIN_LED, OUTPUT);
  digitalWrite(PIN_LED, LOW);
  Serial.println("LISTO");
}

void presionar() {
  if (USAR_SERVO) servo.write(ANGULO_PRESION);
  if (USAR_SALIDA) digitalWrite(PIN_SALIDA, SALIDA_ACTIVA_EN_ALTO ? HIGH : LOW);
  digitalWrite(PIN_LED, HIGH);
  presionando = true;
  soltarMillis = millis() + DURACION_PRESION_MS;
  Serial.println("PRESIONADO");
}

void soltar() {
  if (USAR_SERVO) servo.write(ANGULO_REPOSO);
  if (USAR_SALIDA) digitalWrite(PIN_SALIDA, SALIDA_ACTIVA_EN_ALTO ? LOW : HIGH);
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
