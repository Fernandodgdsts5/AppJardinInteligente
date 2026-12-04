
/*
 * ============================================================
 * JARDIN INTELIGENTE - ESP32 DevKit V1
 * ============================================================
 *
 * Sensores:
 *   - DHT22: temperatura y humedad ambiental.
 *   - Sensor analogico: humedad del suelo.
 *
 * Actuadores:
 *   - Mini bomba de agua mediante rele.
 *   - Humidificador mediante pulsos de control.
 *
 * Comunicacion:
 *   - Bluetooth Low Energy (BLE).
 *   - Telemetria JSON.
 *   - Compatible con Jardin Inteligente Android.
 *
 * Dependencias:
 *   - Arduino-ESP32 3.x (Bluedroid).
 *   - ArduinoJson 7.x.
 *   - DHT sensor library (Adafruit).
 *   - Adafruit Unified Sensor.
 *
 * IMPORTANTE:
 * Verificar GPIO, voltajes, polaridad y cableado.
 * Mantener los actuadores desconectados durante
 * las primeras pruebas.
 * ============================================================
 */

#include <Arduino.h>
#include <DHT.h>
#include <ArduinoJson.h>
#include <Preferences.h>

#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>

#include <atomic>
#include <math.h>
#include <cstring>

#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>

// ============================================================
// 1. CONFIGURACION DEL HARDWARE
// ============================================================

// Habilitacion independiente de los sensores.
// Confirmar el cableado antes de alimentar el circuito.

constexpr bool DHT_HABILITADO = true;
constexpr bool SUELO_HABILITADO = true;

// Cambiar a true solamente despues de verificar
// fisicamente los actuadores y sus etapas de control.

constexpr bool BOMBA_VERIFICADA = false;
constexpr bool HUMIDIFICADOR_VERIFICADO = false;

// GPIO

constexpr int PIN_SUELO = 34;
constexpr int PIN_DHT = 25;
constexpr int PIN_RELE = 27; // conservar mapa actual; original usaba GPIO26 (ahora humidificador)
constexpr int PIN_HUM = 26;

// Tipo de sensor ambiental

constexpr int TIPO_DHT = DHT22;

// Polaridad del rele.
// El firmware original era activo en HIGH; verificar modulo real.

constexpr int RELE_ON = HIGH; // polaridad del firmware original; verificar modulo
constexpr int RELE_OFF =
    RELE_ON == LOW ? HIGH : LOW;

// Polaridad del control del humidificador.
// Supone un circuito de control activo en HIGH.

constexpr int HUM_PULSO_ON = HIGH;
constexpr int HUM_PULSO_OFF = LOW;

// Las referencias deben medirse con el sensor instalado, en la misma escala
// invertida y filtrada que usa leerSensorSuelo(). Los valores antiguos 400/2300
// producian 100 % en aire con el sensor actual. No se reutilizan como respaldo.
constexpr int ADC_SECO_INICIAL = -1;
constexpr int ADC_HUMEDO_INICIAL = -1;

// Conserva el registro anterior sin cargarlo. Esta clave solo recibe extremos
// medidos mediante CALIBRAR / SECO / HUMEDO / GUARDAR en este firmware.
constexpr char CLAVE_CALIBRACION_SUELO[] = "calSueloEMA2";

// Configuracion ADC

constexpr int ADC_MIN = 0;
constexpr int ADC_MAX = 4095;
constexpr int ADC_DIFERENCIA_MINIMA = 100;

// Una muestra cada 100 ms, como en el firmware original.

// Verificar que no existan GPIO duplicados.

static_assert(
    PIN_SUELO != PIN_DHT &&
    PIN_SUELO != PIN_RELE &&
    PIN_SUELO != PIN_HUM &&
    PIN_DHT != PIN_RELE &&
    PIN_DHT != PIN_HUM &&
    PIN_RELE != PIN_HUM,
    "ERROR: existen GPIO duplicados"
);

// ============================================================
// 2. CONFIGURACION BLE
// ============================================================

constexpr char NOMBRE_BLE[] =
    "JardinInteligente";

constexpr char SERVICE_UUID[] =
    "4fafc201-1fb5-459e-8fcc-c5c9c331914b";

constexpr char TELEMETRY_UUID[] =
    "beb5483e-36e1-4688-b7f5-ea07361b26a8";

constexpr char COMMAND_UUID[] =
    "0a3f7d22-8f4a-4a9b-9a8b-1a2b3c4d5e6f";

constexpr uint16_t MTU_SOLICITADO = 256;

constexpr size_t MAX_COMANDO = 256;
constexpr size_t TAMANO_COLA = 8;

// ============================================================
// 3. INTERVALOS DE FUNCIONAMIENTO
// ============================================================

constexpr uint32_t DHT_INTERVALO_MS = 3000;
constexpr uint32_t SUELO_INTERVALO_MS = 100;
constexpr float ALPHA_EMA = 0.07f;
constexpr uint32_t TELEMETRIA_INTERVALO_MS = 1000;

constexpr uint32_t DHT_CADUCIDAD_MS = 9000;
constexpr uint32_t SUELO_CADUCIDAD_MS = 2000;

constexpr uint32_t PULSO_HUM_MS = 250;
constexpr uint32_t REPOSO_HUM_MS = 800;

constexpr uint32_t BOMBA_MAX_MS = 20000;
constexpr uint32_t HUM_MAX_MS = 300000;

// ============================================================
// 4. OBJETOS Y VARIABLES GLOBALES
// ============================================================

DHT dht(PIN_DHT, TIPO_DHT);

BLEServer* servidorBLE = nullptr;
BLECharacteristic* caracteristicaTelemetria = nullptr;

QueueHandle_t colaComandos = nullptr;

std::atomic<bool> bleConectado{false};
std::atomic<bool> desconexionPendiente{false};

std::atomic<uint32_t> epocaBLE{0};
std::atomic<uint16_t> mtuActual{23};

// Ordenes de parada prioritarias.
// No dependen de que exista espacio en la cola.

constexpr uint8_t STOP_BOMBA = 0x01;
constexpr uint8_t STOP_HUM = 0x02;

std::atomic<uint8_t> paradasPendientes{0};

// ============================================================
// 5. MODELO DE COMANDOS
// ============================================================

struct MensajeBLE {
    uint32_t sesion;
    char texto[MAX_COMANDO];
};

// ============================================================
// 6. ESTADO DE LOS SENSORES
// ============================================================

bool temperaturaOk = false;
bool humedadAireOk = false;
bool dhtOk = false;
bool sueloOk = false;

float temperatura = NAN;
float humedadAire = NAN;
float humedadSuelo = NAN;

float adcActual = NAN; // ADC crudo
float emaSuelo = NAN; // ADC invertido y filtrado

uint32_t ultimaTemperaturaValida = 0;
uint32_t ultimaHumedadAireValida = 0;
uint32_t ultimoSueloValido = 0;

uint32_t ultimoADC = 0;
bool adcDisponible = false;

// ============================================================
// 7. CALIBRACION DEL SENSOR DE SUELO
// ============================================================

struct CalibracionSuelo {
    int seco;
    int humedo;
};

int adcSeco = ADC_SECO_INICIAL;
int adcHumedo = ADC_HUMEDO_INICIAL;

int candidatoSeco = -1;
int candidatoHumedo = -1;

bool calibracionEnCurso = false;

// ============================================================
// 8. CONFIGURACION DE LA PLANTA
// ============================================================

bool configOk = false;

float humedadMinima = 0;
float humedadBuena = 0;
float humedadExceso = 0;

// ============================================================
// 9. ESTADO DE LA MINI BOMBA
// ============================================================

bool bombaEncendida = false;

uint32_t inicioBomba = 0;

// ============================================================
// 10. ESTADO DEL HUMIDIFICADOR
// ============================================================
//
// -1: Estado desconocido.
//  0: Apagado.
//  1: Modo 1.
//  2: Modo 2.
//  3: Modo 3.
//
// La secuencia 0 -> 1 -> 2 -> 3 -> 0 debe
// verificarse fisicamente.
//
// El estado es estimado mediante pulsos.
// No constituye una medicion fisica independiente.

int estadoHumidificador = -1;
int objetivoHumidificador = -1;

enum FaseHumidificador {
    HUM_LISTO,
    HUM_PULSANDO,
    HUM_REPOSO
};

FaseHumidificador faseHum = HUM_LISTO;

uint32_t inicioFaseHum = 0;
uint32_t inicioHumidificador = 0;

bool temporizadorHumActivo = false;

// ============================================================
// 11. TEMPORIZADORES GENERALES
// ============================================================

uint32_t tiempoDHT = 0;
uint32_t tiempoSuelo = 0;
uint32_t tiempoTelemetria = 0;

String comandoSerie;

// ============================================================
// 12. FUNCIONES AUXILIARES
// ============================================================

bool intervaloCumplido(
    uint32_t ahora,
    uint32_t anterior,
    uint32_t intervalo
) {
    return ahora - anterior >= intervalo;
}

bool valorValido(
    float valor,
    float minimo,
    float maximo
) {
    return isfinite(valor) &&
           valor >= minimo &&
           valor <= maximo;
}

float redondear1Decimal(float valor) {
    return roundf(valor * 10.0f) / 10.0f;
}

bool calibracionValida(int seco, int humedo) {
    return seco > ADC_MIN &&
           seco < ADC_MAX &&
           humedo > ADC_MIN &&
           humedo < ADC_MAX &&
           abs(seco - humedo) >=
               ADC_DIFERENCIA_MINIMA;
}

bool sensorSueloCalibrado() {
    return !calibracionEnCurso &&
           calibracionValida(adcSeco, adcHumedo);
}

bool existeExcesoHumedad() {
    return sueloOk &&
           configOk &&
           humedadSuelo > humedadExceso;
}

bool humidificadorOcupado() {
    return faseHum != HUM_LISTO ||
           (
               estadoHumidificador >= 0 &&
               objetivoHumidificador !=
                   estadoHumidificador
           );
}

bool bombaDisponible() {
    return BOMBA_VERIFICADA &&
           sensorSueloCalibrado() &&
           sueloOk &&
           configOk;
}

// ============================================================
// 13. MEMORIA NO VOLATIL - CALIBRACION
// ============================================================

void cargarCalibracion() {

    Preferences preferencias;

    if (!preferencias.begin("jardin", true)) {
        Serial.println(
            "[NVS] Sin calibracion almacenada."
        );
        return;
    }

    CalibracionSuelo datos{-1, -1};

    if (
        preferencias.getBytesLength(CLAVE_CALIBRACION_SUELO) ==
        sizeof(datos)
    ) {
        size_t leidos = preferencias.getBytes(
            CLAVE_CALIBRACION_SUELO,
            &datos,
            sizeof(datos)
        );

        if (
            leidos == sizeof(datos) &&
            calibracionValida(
                datos.seco,
                datos.humedo
            )
        ) {
            adcSeco = datos.seco;
            adcHumedo = datos.humedo;
        }
    }

    preferencias.end();

    if (sensorSueloCalibrado()) {
        Serial.printf(
            "[NVS] Calibracion: seco=%d humedo=%d\n",
            adcSeco,
            adcHumedo
        );
    } else {
        Serial.println(
            "[NVS] Sensor de suelo sin calibrar."
        );
    }
}

bool guardarCalibracion(int seco, int humedo) {

    if (!calibracionValida(seco, humedo)) {
        return false;
    }

    Preferences preferencias;

    if (!preferencias.begin("jardin", false)) {
        Serial.println(
            "[NVS] Error al abrir memoria."
        );
        return false;
    }

    CalibracionSuelo datos{seco, humedo};

    size_t escritos = preferencias.putBytes(
        CLAVE_CALIBRACION_SUELO,
        &datos,
        sizeof(datos)
    );

    preferencias.end();

    if (escritos != sizeof(datos)) {
        Serial.println(
            "[NVS] Error al guardar calibracion."
        );
        return false;
    }

    adcSeco = seco;
    adcHumedo = humedo;

    return true;
}

// ============================================================
// 14. CONTROL DE LA MINI BOMBA
// ============================================================

void detenerBomba(const char* motivo) {

    if (BOMBA_VERIFICADA) {
        digitalWrite(PIN_RELE, RELE_OFF);
    }

    if (bombaEncendida) {
        Serial.printf(
            "[BOMBA] Apagada: %s\n",
            motivo
        );
    }

    bombaEncendida = false;
    inicioBomba = 0;
}

bool iniciarBomba() {

    if (!BOMBA_VERIFICADA) {
        Serial.println(
            "[BOMBA] Hardware no verificado."
        );
        return false;
    }

    if (!bleConectado.load()) {
        Serial.println(
            "[BOMBA] BLE desconectado."
        );
        return false;
    }

    if (!sensorSueloCalibrado()) {
        Serial.println(
            "[BOMBA] Sensor sin calibrar."
        );
        return false;
    }

    if (!sueloOk) {
        Serial.println(
            "[BOMBA] Sensor de suelo invalido."
        );
        return false;
    }

    if (
        intervaloCumplido(
            millis(),
            ultimoSueloValido,
            SUELO_CADUCIDAD_MS
        )
    ) {
        Serial.println(
            "[BOMBA] Lectura del suelo caducada."
        );
        return false;
    }

    if (!configOk) {
        Serial.println(
            "[BOMBA] Umbrales no configurados."
        );
        return false;
    }

    if (existeExcesoHumedad()) {
        Serial.println(
            "[BOMBA] Exceso de humedad."
        );
        return false;
    }

    if (!bombaEncendida) {

        digitalWrite(PIN_RELE, RELE_ON);

        bombaEncendida = true;
        inicioBomba = millis();

        Serial.println("[BOMBA] Encendida.");
    }

    return true;
}

void verificarSeguridadBomba(uint32_t ahora) {

    if (!bombaEncendida) {
        return;
    }

    if (!bleConectado.load()) {
        detenerBomba("BLE desconectado");
        return;
    }

    if (!bombaDisponible()) {
        detenerBomba("Sensor o configuracion invalidos");
        return;
    }

    if (existeExcesoHumedad()) {
        detenerBomba("Exceso de humedad");
        return;
    }

    if (
        intervaloCumplido(
            ahora,
            inicioBomba,
            BOMBA_MAX_MS
        )
    ) {
        detenerBomba("Tiempo maximo alcanzado");
    }
}

// ============================================================
// 15. LECTURA DEL SENSOR DHT22
// ============================================================

void leerDHT() {

    if (!DHT_HABILITADO) {

        temperaturaOk = false;
        humedadAireOk = false;
        dhtOk = false;

        temperatura = NAN;
        humedadAire = NAN;

        return;
    }

    float nuevaTemperatura = dht.readTemperature();
    float nuevaHumedad = dht.readHumidity();

    uint32_t ahora = millis();

    temperaturaOk = valorValido(
        nuevaTemperatura,
        -40.0f,
        80.0f
    );

    humedadAireOk = valorValido(
        nuevaHumedad,
        0.0f,
        100.0f
    );

    if (temperaturaOk) {

        temperatura = nuevaTemperatura;
        ultimaTemperaturaValida = ahora;

    } else {

        temperatura = NAN;

        Serial.println(
            "[DHT22] Temperatura invalida."
        );
    }

    if (humedadAireOk) {

        humedadAire = nuevaHumedad;
        ultimaHumedadAireValida = ahora;

    } else {

        humedadAire = NAN;

        Serial.println(
            "[DHT22] Humedad ambiental invalida."
        );
    }

    // Android utiliza esta bandera para validar
    // ambas mediciones ambientales.

    dhtOk = temperaturaOk && humedadAireOk;

    if (dhtOk) {

        Serial.printf(
            "[DHT22] Temperatura: %.1f C | "
            "Humedad ambiental: %.1f %%\n",
            temperatura,
            humedadAire
        );

    } else {

        Serial.println(
            "[DHT22] Revisar alimentacion, "
            "cableado y resistencia pull-up."
        );
    }
}

// ============================================================
// 16. LECTURA DEL SENSOR DE SUELO
// ============================================================

void leerSensorSuelo() {
    if (!SUELO_HABILITADO) {
        sueloOk = adcDisponible = false;
        humedadSuelo = adcActual = emaSuelo = NAN;
        return;
    }

    adcActual = analogRead(PIN_SUELO);
    const uint32_t ahora = millis();
    // Rechazar saturacion antes del filtro: no ocultar un fallo con EMA.
    adcDisponible = isfinite(adcActual) && adcActual > ADC_MIN && adcActual < ADC_MAX;
    if (!adcDisponible) {
        sueloOk = false;
        humedadSuelo = emaSuelo = NAN;
        return;
    }

    const float invertido = 4096.0f - adcActual;
    if (!isfinite(emaSuelo) || intervaloCumplido(ahora, ultimoADC, SUELO_CADUCIDAD_MS)) {
        emaSuelo = invertido; // primera muestra o recuperacion
    } else {
        emaSuelo = ALPHA_EMA * invertido + (1.0f - ALPHA_EMA) * emaSuelo;
    }
    ultimoADC = ahora;

    if (!sensorSueloCalibrado()) {
        sueloOk = false;
        humedadSuelo = NAN;
        return;
    }

    const float porcentaje = 100.0f * (emaSuelo - adcSeco) / (adcHumedo - adcSeco);
    humedadSuelo = constrain(porcentaje, 0.0f, 100.0f);
    sueloOk = isfinite(humedadSuelo);
    if (sueloOk) ultimoSueloValido = ahora;
    else humedadSuelo = NAN;
}

// ============================================================
// 17. CADUCIDAD DE LAS MEDICIONES
// ============================================================

void verificarCaducidad(uint32_t ahora) {

    if (
        temperaturaOk &&
        intervaloCumplido(
            ahora,
            ultimaTemperaturaValida,
            DHT_CADUCIDAD_MS
        )
    ) {

        temperaturaOk = false;
        temperatura = NAN;

        Serial.println(
            "[DHT22] Temperatura caducada."
        );
    }

    if (
        humedadAireOk &&
        intervaloCumplido(
            ahora,
            ultimaHumedadAireValida,
            DHT_CADUCIDAD_MS
        )
    ) {

        humedadAireOk = false;
        humedadAire = NAN;

        Serial.println(
            "[DHT22] Humedad ambiental caducada."
        );
    }

    dhtOk = temperaturaOk && humedadAireOk;

    if (
        sueloOk &&
        intervaloCumplido(
            ahora,
            ultimoSueloValido,
            SUELO_CADUCIDAD_MS
        )
    ) {

        sueloOk = false;
        humedadSuelo = NAN;

        Serial.println(
            "[SUELO] Medicion caducada."
        );
    }
}

// ============================================================
// 18. CONTROL DEL HUMIDIFICADOR
// ============================================================

bool solicitarNivelHumidificador(int nivel) {

    if (!HUMIDIFICADOR_VERIFICADO) {

        Serial.println(
            "[HUM] Hardware no verificado."
        );

        return false;
    }

    if (estadoHumidificador < 0) {

        Serial.println(
            "[HUM] Estado sin sincronizar."
        );

        return false;
    }

    if (nivel < 0 || nivel > 3) {

        Serial.println(
            "[HUM] Nivel invalido."
        );

        return false;
    }

    // Encender requiere una conexion activa.
    // Apagar puede solicitarse sin conexion.

    if (nivel != 0 && !bleConectado.load()) {

        Serial.println(
            "[HUM] BLE desconectado."
        );

        return false;
    }

    objetivoHumidificador = nivel;

    Serial.printf(
        "[HUM] Nivel solicitado: %d\n",
        nivel
    );

    return true;
}

void actualizarHumidificador(uint32_t ahora) {

    if (!HUMIDIFICADOR_VERIFICADO) {
        return;
    }

    // Finalizar el pulso actual.

    if (
        faseHum == HUM_PULSANDO &&
        intervaloCumplido(
            ahora,
            inicioFaseHum,
            PULSO_HUM_MS
        )
    ) {

        digitalWrite(
            PIN_HUM,
            HUM_PULSO_OFF
        );

        estadoHumidificador =
            (estadoHumidificador + 1) % 4;

        if (estadoHumidificador == 0) {

            temporizadorHumActivo = false;

        } else if (!temporizadorHumActivo) {

            inicioHumidificador = ahora;
            temporizadorHumActivo = true;
        }

        faseHum = HUM_REPOSO;
        inicioFaseHum = ahora;

        Serial.printf(
            "[HUM] Estado estimado: %d\n",
            estadoHumidificador
        );
    }

    // Esperar entre pulsos.

    if (
        faseHum == HUM_REPOSO &&
        intervaloCumplido(
            ahora,
            inicioFaseHum,
            REPOSO_HUM_MS
        )
    ) {

        faseHum = HUM_LISTO;
    }

    // Iniciar un nuevo pulso cuando sea necesario.

    if (
        faseHum == HUM_LISTO &&
        estadoHumidificador >= 0 &&
        objetivoHumidificador >= 0 &&
        estadoHumidificador !=
            objetivoHumidificador
    ) {

        digitalWrite(
            PIN_HUM,
            HUM_PULSO_ON
        );

        faseHum = HUM_PULSANDO;
        inicioFaseHum = ahora;

        Serial.println("[HUM] Pulso iniciado.");
    }
}

void verificarSeguridadHumidificador(
    uint32_t ahora
) {

    if (!HUMIDIFICADOR_VERIFICADO) {
        return;
    }

    if (estadoHumidificador < 0) {
        return;
    }

    if (
        !bleConectado.load() &&
        objetivoHumidificador != 0
    ) {

        solicitarNivelHumidificador(0);
    }

    if (
        temporizadorHumActivo &&
        intervaloCumplido(
            ahora,
            inicioHumidificador,
            HUM_MAX_MS
        ) &&
        objetivoHumidificador != 0
    ) {

        Serial.println(
            "[HUM] Tiempo maximo alcanzado."
        );

        solicitarNivelHumidificador(0);
    }
}

// ============================================================
// 19. CALLBACKS BLE - CONEXION
// ============================================================

class ServidorCallbacks :
    public BLEServerCallbacks {

    void onConnect(
        BLEServer* servidor
    ) override {

        mtuActual.store(23);

        epocaBLE.fetch_add(1);

        bleConectado.store(true);

        Serial.println(
            "[BLE] Cliente conectado."
        );
    }

    void onDisconnect(
        BLEServer* servidor
    ) override {

        bleConectado.store(false);

        epocaBLE.fetch_add(1);

        desconexionPendiente.store(true);

        mtuActual.store(23);

        Serial.println(
            "[BLE] Cliente desconectado."
        );
    }

    void onMtuChanged(
        BLEServer* servidor,
        esp_ble_gatts_cb_param_t* parametro
    ) override {

        if (parametro != nullptr) {

            mtuActual.store(
                parametro->mtu.mtu
            );

            Serial.printf(
                "[BLE] MTU negociado: %u\n",
                static_cast<unsigned>(
                    mtuActual.load()
                )
            );
        }
    }
};

// ============================================================
// 20. CALLBACK BLE - RECEPCION DE COMANDOS
// ============================================================

class ComandoCallbacks :
    public BLECharacteristicCallbacks {

    void onWrite(
        BLECharacteristic* caracteristica
    ) override {

        const uint32_t sesionRecibida =
            epocaBLE.load();

        if (!bleConectado.load()) {
            return;
        }

        String recibido =
            caracteristica->getValue();

        size_t longitud = recibido.length();

        if (
            longitud == 0 ||
            longitud >= MAX_COMANDO
        ) {

            Serial.println(
                "[BLE] Comando vacio o demasiado largo."
            );

            return;
        }

        JsonDocument documento;

        DeserializationError error =
            deserializeJson(
                documento,
                recibido.c_str(),
                longitud
            );

        if (error || !documento.is<JsonObject>()) {

            Serial.println(
                "[BLE] JSON de comando invalido."
            );

            return;
        }

        if (
            !bleConectado.load() ||
            epocaBLE.load() != sesionRecibida
        ) {
            return;
        }

        const char* accion =
            documento["accion"] | "";

        // Los comandos de parada son prioritarios
        // y no dependen del espacio de la cola.

        if (strcmp(accion, "detener") == 0) {

            paradasPendientes.fetch_or(
                STOP_BOMBA
            );

            return;
        }

        if (
            strcmp(
                accion,
                "humidificador_off"
            ) == 0
        ) {

            paradasPendientes.fetch_or(
                STOP_HUM
            );

            return;
        }

        MensajeBLE mensaje{};

        mensaje.sesion = sesionRecibida;

        recibido.toCharArray(
            mensaje.texto,
            sizeof(mensaje.texto)
        );

        if (
            xQueueSend(
                colaComandos,
                &mensaje,
                0
            ) != pdTRUE
        ) {

            Serial.println(
                "[BLE] Cola llena. "
                "Comando descartado."
            );
        }
    }
};

// ============================================================
// 21. CONFIGURACION DE UMBRALES
// ============================================================

bool procesarConfiguracion(
    JsonDocument& documento
) {

    if (
        !documento["humedadMinima"].is<float>() ||
        !documento["humedadBuena"].is<float>() ||
        !documento["humedadExceso"].is<float>()
    ) {

        configOk = false;

        detenerBomba(
            "Configuracion incompleta"
        );

        Serial.println(
            "[CONFIG] Campos ausentes o invalidos."
        );

        return false;
    }

    float minima =
        documento["humedadMinima"].as<float>();

    float buena =
        documento["humedadBuena"].as<float>();

    float exceso =
        documento["humedadExceso"].as<float>();

    bool valida =
        isfinite(minima) &&
        isfinite(buena) &&
        isfinite(exceso) &&
        minima >= 0 &&
        minima < buena &&
        buena < exceso &&
        exceso <= 100;

    if (!valida) {

        configOk = false;

        detenerBomba(
            "Umbrales invalidos"
        );

        Serial.println(
            "[CONFIG] Umbrales rechazados."
        );

        return false;
    }

    humedadMinima = minima;
    humedadBuena = buena;
    humedadExceso = exceso;

    configOk = true;

    Serial.printf(
        "[CONFIG] Umbrales aceptados: "
        "min=%.1f buena=%.1f exceso=%.1f\n",
        humedadMinima,
        humedadBuena,
        humedadExceso
    );

    if (existeExcesoHumedad()) {

        detenerBomba(
            "Exceso segun nueva configuracion"
        );
    }

    return true;
}

// ============================================================
// 22. PROCESAMIENTO DE COMANDOS BLE
// ============================================================

void procesarComando(const char* texto) {

    JsonDocument documento;

    DeserializationError error =
        deserializeJson(documento, texto);

    if (error || !documento.is<JsonObject>()) {

        Serial.printf(
            "[JSON] Error: %s\n",
            error.c_str()
        );

        return;
    }

    if (documento["accion"].is<const char*>()) {

        const char* accion =
            documento["accion"].as<const char*>();

        if (strcmp(accion, "regar") == 0) {

            iniciarBomba();

        } else if (
            strcmp(accion, "detener") == 0
        ) {

            detenerBomba("Comando Android");

        } else if (
            strcmp(
                accion,
                "humidificador_set"
            ) == 0
        ) {

            if (documento["nivel"].is<int>()) {

                int nivel =
                    documento["nivel"].as<int>();

                solicitarNivelHumidificador(
                    nivel
                );

            } else {

                Serial.println(
                    "[HUM] Nivel ausente o invalido."
                );
            }

        } else if (
            strcmp(
                accion,
                "humidificador_off"
            ) == 0
        ) {

            solicitarNivelHumidificador(0);

        } else {

            Serial.printf(
                "[BLE] Accion desconocida: %s\n",
                accion
            );
        }

        return;
    }

    if (
        documento.containsKey("humedadMinima") ||
        documento.containsKey("humedadBuena") ||
        documento.containsKey("humedadExceso")
    ) {

        procesarConfiguracion(documento);

    } else {

        Serial.println(
            "[BLE] Mensaje no reconocido."
        );
    }
}

// ============================================================
// 23. PROCESAMIENTO PRIORITARIO DE PARADAS
// ============================================================

bool procesarParadasPrioritarias() {

    uint8_t paradas =
        paradasPendientes.exchange(0);

    if (paradas == 0) {
        return false;
    }

    // Elimina posibles ordenes de encendido
    // pendientes anteriores a una parada.
    //
    // Android puede volver a enviar una
    // configuracion si fue descartada.

    xQueueReset(colaComandos);

    if (paradas & STOP_BOMBA) {

        detenerBomba(
            "Parada BLE prioritaria"
        );
    }

    if (paradas & STOP_HUM) {

        solicitarNivelHumidificador(0);
    }

    return true;
}

void procesarColaBLE() {

    if (procesarParadasPrioritarias()) {
        return;
    }

    MensajeBLE mensaje;

    // Limita el trabajo por iteracion.

    for (
        int i = 0;
        i < static_cast<int>(TAMANO_COLA);
        i++
    ) {

        if (procesarParadasPrioritarias()) {
            break;
        }

        if (
            xQueueReceive(
                colaComandos,
                &mensaje,
                0
            ) != pdTRUE
        ) {
            break;
        }

        if (
            !bleConectado.load() ||
            mensaje.sesion != epocaBLE.load()
        ) {
            continue;
        }

        procesarComando(mensaje.texto);
    }

    procesarParadasPrioritarias();
}

// ============================================================
// 24. GESTION DE DESCONEXION BLE
// ============================================================

void gestionarDesconexion() {

    if (!desconexionPendiente.exchange(false)) {
        return;
    }

    detenerBomba("Desconexion BLE");

    configOk = false;

    if (estadoHumidificador >= 0) {

        solicitarNivelHumidificador(0);
    }

    // Los comandos antiguos se descartan
    // mediante su identificador de sesion.

    if (!bleConectado.load()) {

        xQueueReset(colaComandos);

        BLEDevice::startAdvertising();

        Serial.println(
            "[BLE] Publicidad reiniciada."
        );
    }
}

// ============================================================
// 25. GENERACION Y ENVIO DE TELEMETRIA
// ============================================================

void enviarTelemetria() {

    JsonDocument documento;

    // Humedad del suelo

    if (sueloOk) {

        documento["humedad"] =
            redondear1Decimal(humedadSuelo);

    } else {

        documento["humedad"] = nullptr;
    }

    // Temperatura ambiental

    if (temperaturaOk) {

        documento["tempAmbiente"] =
            redondear1Decimal(temperatura);

    } else {

        documento["tempAmbiente"] = nullptr;
    }

    // Humedad ambiental

    if (humedadAireOk) {

        documento["humAmbiente"] =
            redondear1Decimal(humedadAire);

    } else {

        documento["humAmbiente"] = nullptr;
    }

    // Estado de los actuadores

    documento["bomba"] =
        bombaEncendida;

    documento["humidificadorState"] =
        estadoHumidificador;

    documento["humidificadorBusy"] =
        humidificadorOcupado();

    // Banderas de validacion

    documento["sensorDhtOk"] =
        dhtOk;

    documento["sensorSueloOk"] =
        sueloOk;

    documento["configOk"] =
        bombaDisponible();

    documento["exceso"] =
        existeExcesoHumedad();

    // Se conserva la semantica del protocolo
    // anterior: conectado representa sueloOk.
    // Android utiliza GATT para conocer
    // la conexion Bluetooth real.

    documento["conectado"] =
        sueloOk;

    if (documento.overflowed()) {

        Serial.println(
            "[JSON] Memoria insuficiente."
        );

        return;
    }

    String mensaje;

    size_t longitudEsperada =
        measureJson(documento);

    if (!mensaje.reserve(longitudEsperada + 1)) {

        Serial.println(
            "[JSON] Error al reservar memoria."
        );

        return;
    }

    size_t longitudEscrita =
        serializeJson(documento, mensaje);

    if (
        longitudEscrita == 0 ||
        longitudEscrita != longitudEsperada ||
        mensaje.length() != longitudEsperada
    ) {

        Serial.println(
            "[JSON] Error de serializacion."
        );

        return;
    }

    // Diagnostico local.

    if (adcDisponible) {

        Serial.printf(
            "[ADC] Crudo=%.1f EMA invertida=%.1f seco=%d humedo=%d "
            "calibrado=%s\n",
            adcActual,
            emaSuelo,
            adcSeco,
            adcHumedo,
            sensorSueloCalibrado()
                ? "SI"
                : "NO"
        );
    }

    Serial.print("[TELEMETRIA] ");
    Serial.println(mensaje);

    if (
        !bleConectado.load() ||
        caracteristicaTelemetria == nullptr
    ) {
        return;
    }

    uint16_t mtu = mtuActual.load();

    // Una notificacion ATT admite MTU - 3 bytes.

    if (mensaje.length() + 3 > mtu) {

        Serial.printf(
            "[BLE] MTU insuficiente. "
            "Actual=%u necesario=%u\n",
            static_cast<unsigned>(mtu),
            static_cast<unsigned>(
                mensaje.length() + 3
            )
        );

        return;
    }

    caracteristicaTelemetria->setValue(
        mensaje
    );

    caracteristicaTelemetria->notify();

    Serial.printf(
        "[BLE] Notificacion solicitada: "
        "%u bytes, MTU=%u\n",
        static_cast<unsigned>(mensaje.length()),
        static_cast<unsigned>(mtu)
    );
}

// ============================================================
// 26. CALIBRACION MEDIANTE PUERTO SERIE
// ============================================================

void iniciarCalibracion() {

    if (!SUELO_HABILITADO) {

        Serial.println(
            "[CAL] Sensor de suelo deshabilitado."
        );

        return;
    }

    detenerBomba("Calibracion del sensor");

    calibracionEnCurso = true;

    candidatoSeco = -1;
    candidatoHumedo = -1;

    sueloOk = false;
    humedadSuelo = NAN;

    Serial.println(
        "[CAL] Calibracion iniciada."
    );

    Serial.println(
        "[CAL] Colocar el sensor en la referencia seca, "
        "esperar al menos 7 segundos y enviar SECO. Repetir para HUMEDO."
    );
}

void capturarCalibracion(bool esSeco) {

    if (!calibracionEnCurso) {

        Serial.println(
            "[CAL] Enviar CALIBRAR primero."
        );

        return;
    }

    if (
        !adcDisponible ||
        !isfinite(emaSuelo) ||
        intervaloCumplido(
            millis(),
            ultimoADC,
            SUELO_CADUCIDAD_MS
        )
    ) {

        Serial.println(
            "[CAL] No existe una lectura ADC vigente."
        );

        return;
    }

    int valor = static_cast<int>(
        roundf(emaSuelo)
    );

    if (valor <= ADC_MIN || valor >= ADC_MAX) {

        Serial.println(
            "[CAL] ADC saturado. "
            "Revisar circuito antes de calibrar."
        );

        return;
    }

    if (esSeco) {

        candidatoSeco = valor;

        Serial.printf(
            "[CAL] Referencia seca (EMA invertida): %d\n",
            candidatoSeco
        );

    } else {

        candidatoHumedo = valor;

        Serial.printf(
            "[CAL] Referencia humeda (EMA invertida): %d\n",
            candidatoHumedo
        );
    }
}

void confirmarCalibracion() {

    if (!calibracionEnCurso) {

        Serial.println(
            "[CAL] No hay calibracion pendiente."
        );

        return;
    }

    if (
        !calibracionValida(
            candidatoSeco,
            candidatoHumedo
        )
    ) {

        Serial.println(
            "[CAL] Calibracion invalida."
        );

        Serial.println(
            "[CAL] Los extremos deben diferir "
            "al menos en 100 unidades ADC."
        );

        return;
    }

    if (
        guardarCalibracion(
            candidatoSeco,
            candidatoHumedo
        )
    ) {

        calibracionEnCurso = false;

        sueloOk = false;
        humedadSuelo = NAN;

        Serial.printf(
            "[CAL] Guardado correctamente. "
            "Seco=%d Humedo=%d\n",
            adcSeco,
            adcHumedo
        );

        leerSensorSuelo();

    } else {

        Serial.println(
            "[CAL] Error al guardar."
        );
    }
}

void cancelarCalibracion() {

    calibracionEnCurso = false;

    candidatoSeco = -1;
    candidatoHumedo = -1;

    sueloOk = false;
    humedadSuelo = NAN;

    Serial.println(
        "[CAL] Calibracion cancelada."
    );
}

void borrarCalibracion() {

    detenerBomba("Borrado de calibracion");

    Preferences preferencias;

    if (!preferencias.begin("jardin", false)) {

        Serial.println(
            "[CAL] Error al abrir memoria."
        );

        return;
    }

    bool eliminado =
        !preferencias.isKey(CLAVE_CALIBRACION_SUELO) ||
        preferencias.remove(CLAVE_CALIBRACION_SUELO);

    preferencias.end();

    if (!eliminado) {

        Serial.println(
            "[CAL] No se pudo borrar la calibracion."
        );

        return;
    }

    adcSeco = ADC_SECO_INICIAL;
    adcHumedo = ADC_HUMEDO_INICIAL;

    candidatoSeco = -1;
    candidatoHumedo = -1;

    calibracionEnCurso = false;

    sueloOk = false;
    humedadSuelo = NAN;

    Serial.println(
        "[CAL] Calibracion eliminada."
    );

    if (
        calibracionValida(
            ADC_SECO_INICIAL,
            ADC_HUMEDO_INICIAL
        )
    ) {

        Serial.println(
            "[CAL] Se restauraron los valores originales del sketch."
        );
    }
}

// ============================================================
// 27. DIAGNOSTICO POR PUERTO SERIE
// ============================================================

void mostrarEstado() {

    Serial.println();
    Serial.println(
        "========== ESTADO DEL SISTEMA =========="
    );

    Serial.printf(
        "BLE conectado: %s\n",
        bleConectado.load() ? "SI" : "NO"
    );

    Serial.printf(
        "MTU: %u\n",
        static_cast<unsigned>(
            mtuActual.load()
        )
    );

    Serial.printf(
        "DHT habilitado: %s\n",
        DHT_HABILITADO ? "SI" : "NO"
    );

    Serial.printf(
        "DHT valido: %s\n",
        dhtOk ? "SI" : "NO"
    );

    Serial.printf(
        "Temperatura: %.1f C\n",
        temperatura
    );

    Serial.printf(
        "Humedad ambiental: %.1f %%\n",
        humedadAire
    );

    Serial.printf(
        "ADC crudo: %.1f\n",
        adcActual
    );

    Serial.printf("EMA invertida: %.1f\n", emaSuelo);

    Serial.printf(
        "ADC seco: %d\n",
        adcSeco
    );

    Serial.printf(
        "ADC humedo: %d\n",
        adcHumedo
    );

    Serial.printf(
        "Suelo calibrado: %s\n",
        sensorSueloCalibrado() ? "SI" : "NO"
    );

    Serial.printf(
        "Humedad del suelo: %.1f %%\n",
        humedadSuelo
    );

    Serial.printf(
        "Sensor suelo valido: %s\n",
        sueloOk ? "SI" : "NO"
    );

    Serial.printf(
        "Configuracion recibida: %s\n",
        configOk ? "SI" : "NO"
    );

    Serial.printf(
        "Umbrales: %.1f / %.1f / %.1f\n",
        humedadMinima,
        humedadBuena,
        humedadExceso
    );

    Serial.printf(
        "Bomba verificada: %s\n",
        BOMBA_VERIFICADA ? "SI" : "NO"
    );

    Serial.printf(
        "Bomba activa: %s\n",
        bombaEncendida ? "SI" : "NO"
    );

    Serial.printf(
        "Humidificador verificado: %s\n",
        HUMIDIFICADOR_VERIFICADO ? "SI" : "NO"
    );

    Serial.printf(
        "Humidificador estado estimado: %d\n",
        estadoHumidificador
    );

    Serial.printf(
        "Humidificador objetivo: %d\n",
        objetivoHumidificador
    );

    Serial.println(
        "======================================="
    );
}

void mostrarAyuda() {

    Serial.println();
    Serial.println(
        "========== COMANDOS SERIE =========="
    );

    Serial.println(
        "AYUDA        : Mostrar comandos."
    );

    Serial.println(
        "ESTADO       : Diagnostico completo."
    );

    Serial.println(
        "ADC          : Mostrar lectura analogica."
    );

    Serial.println(
        "CALIBRAR     : Iniciar calibracion."
    );

    Serial.println(
        "SECO         : Capturar referencia seca."
    );

    Serial.println(
        "HUMEDO       : Capturar referencia humeda."
    );

    Serial.println(
        "GUARDAR      : Guardar calibracion."
    );

    Serial.println(
        "CANCELAR     : Cancelar calibracion."
    );

    Serial.println(
        "BORRAR_CAL   : Eliminar calibracion."
    );

    Serial.println(
        "SINCRONIZAR  : Declarar humidificador "
        "fisicamente apagado."
    );

    Serial.println(
        "DETENER      : Apagar bomba."
    );

    Serial.println(
        "HUM_OFF      : Solicitar apagar humidificador."
    );

    Serial.println(
        "===================================="
    );
}

// ============================================================
// 28. COMANDOS DEL MONITOR SERIE
// ============================================================

void procesarComandoSerie(String comando) {

    comando.trim();
    comando.toUpperCase();

    if (comando.length() == 0) {
        return;
    }

    if (comando == "AYUDA") {

        mostrarAyuda();

    } else if (comando == "ESTADO") {

        mostrarEstado();

    } else if (comando == "ADC") {

        Serial.printf(
            "[ADC] Crudo: %.1f | EMA invertida: %.1f\n",
            adcActual, emaSuelo
        );

    } else if (comando == "CALIBRAR") {

        iniciarCalibracion();

    } else if (comando == "SECO") {

        capturarCalibracion(true);

    } else if (comando == "HUMEDO") {

        capturarCalibracion(false);

    } else if (comando == "GUARDAR") {

        confirmarCalibracion();

    } else if (comando == "CANCELAR") {

        cancelarCalibracion();

    } else if (comando == "BORRAR_CAL") {

        borrarCalibracion();

    } else if (comando == "DETENER") {

        detenerBomba("Comando serie");

    } else if (comando == "HUM_OFF") {

        solicitarNivelHumidificador(0);

    } else if (comando == "SINCRONIZAR") {

        // Ejecutar UNICAMENTE despues de
        // verificar fisicamente que el
        // humidificador esta apagado.

        if (
            HUMIDIFICADOR_VERIFICADO &&
            !humidificadorOcupado()
        ) {

            digitalWrite(
                PIN_HUM,
                HUM_PULSO_OFF
            );

            estadoHumidificador = 0;
            objetivoHumidificador = 0;

            temporizadorHumActivo = false;

            Serial.println(
                "[HUM] Sincronizado como apagado "
                "por confirmacion del operador."
            );

        } else {

            Serial.println(
                "[HUM] Hardware no verificado "
                "o transicion en curso."
            );
        }

    } else {

        Serial.println(
            "[SERIE] Comando desconocido. "
            "Escribir AYUDA."
        );
    }
}

void leerPuertoSerie() {

    // Limitar el procesamiento para evitar
    // bloquear los temporizadores.

    for (
        int i = 0;
        i < 64 && Serial.available();
        i++
    ) {

        char caracter = Serial.read();

        if (
            caracter == '\n' ||
            caracter == '\r'
        ) {

            if (comandoSerie.length() > 0) {

                procesarComandoSerie(
                    comandoSerie
                );

                comandoSerie = "";
            }

        } else if (
            comandoSerie.length() < 64
        ) {

            comandoSerie += caracter;

        } else {

            comandoSerie = "";

            Serial.println(
                "[SERIE] Comando demasiado largo."
            );
        }
    }
}

// ============================================================
// 29. INICIALIZACION DEL HARDWARE
// ============================================================

void inicializarHardware() {

    // Actuadores: establecer estado seguro.
    // El circuito externo debe disponer de
    // polarizacion segura durante el arranque.

    if (BOMBA_VERIFICADA) {

        digitalWrite(PIN_RELE, RELE_OFF);

        pinMode(PIN_RELE, OUTPUT);

        digitalWrite(PIN_RELE, RELE_OFF);

        Serial.println(
            "[HW] Bomba inicializada."
        );

    } else {

        Serial.println(
            "[HW] Bomba deshabilitada."
        );
    }

    if (HUMIDIFICADOR_VERIFICADO) {

        digitalWrite(
            PIN_HUM,
            HUM_PULSO_OFF
        );

        pinMode(PIN_HUM, OUTPUT);

        digitalWrite(
            PIN_HUM,
            HUM_PULSO_OFF
        );

        Serial.println(
            "[HW] Control de humidificador "
            "inicializado. Estado desconocido."
        );

    } else {

        Serial.println(
            "[HW] Humidificador deshabilitado."
        );
    }

    // Sensor DHT22.

    if (DHT_HABILITADO) {

        dht.begin();

        Serial.printf(
            "[HW] DHT22 iniciado en GPIO %d\n",
            PIN_DHT
        );
    }

    // Sensor analogico del suelo.

    if (SUELO_HABILITADO) {

        analogReadResolution(12);

        pinMode(PIN_SUELO, INPUT);

        Serial.printf(
            "[HW] Sensor de suelo en GPIO %d\n",
            PIN_SUELO
        );
    }
}

// ============================================================
// 30. INICIALIZACION BLE
// ============================================================

bool inicializarBLE() {

    colaComandos = xQueueCreate(
        TAMANO_COLA,
        sizeof(MensajeBLE)
    );

    if (colaComandos == nullptr) {

        Serial.println(
            "[BLE] Error al crear cola."
        );

        return false;
    }

    BLEDevice::init(NOMBRE_BLE);

    BLEDevice::setMTU(MTU_SOLICITADO);

    servidorBLE = BLEDevice::createServer();

    if (servidorBLE == nullptr) {

        Serial.println(
            "[BLE] Error al crear servidor."
        );

        return false;
    }

    servidorBLE->setCallbacks(
        new ServidorCallbacks()
    );

    BLEService* servicio =
        servidorBLE->createService(
            SERVICE_UUID
        );

    if (servicio == nullptr) {

        Serial.println(
            "[BLE] Error al crear servicio."
        );

        return false;
    }

    caracteristicaTelemetria =
        servicio->createCharacteristic(
            TELEMETRY_UUID,
            BLECharacteristic::PROPERTY_READ |
            BLECharacteristic::PROPERTY_NOTIFY
        );

    if (caracteristicaTelemetria == nullptr) {

        Serial.println(
            "[BLE] Error al crear telemetria."
        );

        return false;
    }

    caracteristicaTelemetria->addDescriptor(
        new BLE2902()
    );

    BLECharacteristic* caracteristicaComandos =
        servicio->createCharacteristic(
            COMMAND_UUID,
            BLECharacteristic::PROPERTY_WRITE |
            BLECharacteristic::PROPERTY_WRITE_NR
        );

    if (caracteristicaComandos == nullptr) {

        Serial.println(
            "[BLE] Error al crear comandos."
        );

        return false;
    }

    caracteristicaComandos->setCallbacks(
        new ComandoCallbacks()
    );

    servicio->start();

    BLEAdvertising* publicidad =
        BLEDevice::getAdvertising();

    if (publicidad == nullptr) {

        Serial.println(
            "[BLE] Error al configurar publicidad."
        );

        return false;
    }

    publicidad->addServiceUUID(SERVICE_UUID);

    publicidad->setScanResponse(true);

    BLEDevice::startAdvertising();

    Serial.println(
        "[BLE] Servidor iniciado correctamente."
    );

    Serial.printf(
        "[BLE] Nombre: %s\n",
        NOMBRE_BLE
    );

    return true;
}

// ============================================================
// 31. SETUP
// ============================================================

bool sistemaBLEListo = false;

void setup() {

    Serial.begin(115200);

    Serial.println();
    Serial.println(
        "===================================="
    );

    Serial.println(
        "       JARDIN INTELIGENTE"
    );

    Serial.println(
        "       ESP32 - Firmware corregido"
    );

    Serial.println(
        "===================================="
    );

    inicializarHardware();

    cargarCalibracion();

    sistemaBLEListo = inicializarBLE();

    if (!sistemaBLEListo) {

        detenerBomba("Error de inicializacion BLE");

        Serial.println(
            "[ERROR] BLE no disponible. "
            "Diagnostico de sensores activo."
        );
    }

    uint32_t ahora = millis();

    // Permitir una primera lectura ADC inmediata.
    // El DHT22 dispone de su intervalo inicial
    // de estabilizacion antes de la primera lectura.

    tiempoSuelo =
        ahora - SUELO_INTERVALO_MS;

    tiempoDHT = ahora;

    tiempoTelemetria = ahora;

    comandoSerie.reserve(65);

    mostrarAyuda();

    Serial.println("[SISTEMA] Inicializado.");
}

// ============================================================
// 32. LOOP PRINCIPAL
// ============================================================

void loop() {

    uint32_t ahora = millis();

    // 1. Gestionar eventos de desconexion.

    if (sistemaBLEListo) {

        gestionarDesconexion();

        procesarParadasPrioritarias();
    }

    // 2. Actualizar caducidad y seguridad.

    verificarCaducidad(ahora);

    verificarSeguridadBomba(ahora);

    verificarSeguridadHumidificador(ahora);

    // 3. Atender los pulsos del humidificador.

    actualizarHumidificador(millis());

    // 4. Leer el sensor de suelo.

    ahora = millis();

    if (
        intervaloCumplido(
            ahora,
            tiempoSuelo,
            SUELO_INTERVALO_MS
        )
    ) {

        tiempoSuelo = ahora;

        leerSensorSuelo();
    }

    // 5. Revalidar bomba con la nueva medicion.

    verificarCaducidad(millis());

    verificarSeguridadBomba(millis());

    // 6. Procesar comandos BLE.
    // Evitar procesamiento JSON durante un pulso.

    if (
        sistemaBLEListo &&
        faseHum != HUM_PULSANDO
    ) {

        procesarColaBLE();
    }

    // 7. Procesar ordenes locales.

    if (faseHum != HUM_PULSANDO) {

        leerPuertoSerie();
    }

    // 8. Comprobar transiciones y seguridad.

    verificarSeguridadHumidificador(millis());

    actualizarHumidificador(millis());

    // 9. Leer el DHT22 sin interferir con
    // los pulsos de control del humidificador.

    ahora = millis();

    if (
        faseHum != HUM_PULSANDO &&
        intervaloCumplido(
            ahora,
            tiempoDHT,
            DHT_INTERVALO_MS
        )
    ) {

        tiempoDHT = ahora;

        leerDHT();
    }

    // 10. Enviar la telemetria JSON.

    ahora = millis();

    verificarCaducidad(ahora);

    verificarSeguridadBomba(ahora);

    if (
        faseHum != HUM_PULSANDO &&
        intervaloCumplido(
            ahora,
            tiempoTelemetria,
            TELEMETRIA_INTERVALO_MS
        )
    ) {

        tiempoTelemetria = ahora;

        enviarTelemetria();
    }

    // Ceder tiempo al sistema FreeRTOS.

    delay(2);
}
