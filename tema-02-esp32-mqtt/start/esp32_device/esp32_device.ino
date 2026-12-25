// Device-ul IoT din tema 01, de data aceasta pe un ESP32-C3 Super Mini.
//
// Aceeași logică și același protocol ca device-simulator din tema 01, cu trei
// taskuri FreeRTOS în loc de trei thread-uri Java:
//
//   task periodic --(coada de alarme)--> task sporadic
//        |                                     |
//        +---- telemetry ---> MQTT <--- alarm -+
//                              |
//                          commands --> command_received() --(coada de comenzi)--> task aperiodic ---> status
//
// Gata implementate (nu trebuie modificate):
//   config.h         setările: Wi-Fi, broker, STUDENT, valorile inițiale; DEVICE_ID
//                    se citește din adresa MAC a plăcii
//   connection.h/cpp Wi-Fi, ora exactă (SNTP), clientul MQTT, mqtt_publish(), epoch_ms()
//
// Așa cum este, schița se conectează la Wi-Fi și la broker și afișează pe
// Serial comenzile primite. Taskurile le scrieți voi: TODO 0 ... TODO 3.
// Exemplele de pornire sunt în laboratorul 0 din rt-labs-esp32c3; vezi
// exemple/README.md din folderul temei.
//
// Placa: ESP32C3 Dev Module, USB CDC On Boot: Enabled. Serial Monitor: 115200 baud.

#include <errno.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>

#include "config.h"
#include "connection.h"

// Prioritățile taskurilor (între 2 și 19). Taskul sporadic este tratat ca un task
// periodic cu perioada egală cu intervalul minim între sosiri (5000 ms), deci, după
// regula Rate Monotonic, are prioritate mai mică decât taskul periodic (T = 2000 ms).
// Taskul aperiodic are prioritatea cea mai mică: comenzile au doar termene soft.
const UBaseType_t PRIORITY_PERIODIC = 4;
const UBaseType_t PRIORITY_SPORADIC = 3;
const UBaseType_t PRIORITY_APERIODIC = 2;

// Stiva taskurilor, în octeți: snprintf / Serial.printf cu numere zecimale au nevoie de stivă.
const uint32_t TASK_STACK = 6144;

const UBaseType_t ALARM_QUEUE_LENGTH = 5;
const UBaseType_t COMMAND_QUEUE_LENGTH = 10;

// Perioada și pragul: modificate de taskul aperiodic, citite de taskul periodic.
volatile uint32_t period_ms = PERIOD_MS_INITIAL;
volatile float threshold = THRESHOLD_INITIAL;

// Un eveniment de alarmă, pus în coadă prin valoare. Pragul este transmis împreună cu
// temperatura, ca alarma să conțină exact pragul depășit, chiar dacă între timp sosește
// un SET_THRESHOLD; momentul sosirii este folosit pentru intervalul minim între sosiri.
struct AlarmEvent {
    float temperature;
    float threshold;
    uint32_t arrival_ms;   // millis()
};

// O comandă primită, cu textul copiat în element (nu un pointer).
struct Command {
    char text[COMMAND_MAX_LEN];
};

QueueHandle_t alarm_queue;
QueueHandle_t command_queue;

// Temperatura cipului, în °C, de la senzorul intern al ESP32-C3.
// Este temperatura siliciului, nu a camerei: imediat după pornirea Wi-Fi-ului
// poate fi în jur de 50 °C, apoi scade în câteva minute spre 35-40 °C.
// Rezoluția este de aproximativ 1 °C. Ca să provocați alarme, puneți pragul
// cu SET_THRESHOLD cu un grad sub valoarea citită.
float read_temperature(void) {
    return temperatureRead();
}

// TASK PERIODIC: eliberări pe grila r_k = r_0 + kT, cu așteptare absolută (xTaskDelayUntil).
void periodic_task(void* arg) {
    TickType_t release = xTaskGetTickCount();   // r_0
    uint32_t k = 0;
    for (;;) {
        // întârzierea jobului față de eliberarea lui de pe grilă: L_k = s_k - r_k
        uint32_t lateness_ms = (xTaskGetTickCount() - release) * portTICK_PERIOD_MS;

        float t = read_temperature();
        char message[96];
        snprintf(message, sizeof(message), "%s;%lld;%.2f", DEVICE_ID, (long long)epoch_ms(), t);
        mqtt_publish("telemetry", message);

        // alarma nu se tratează aici: doar semnalăm evenimentul taskului sporadic (timeout 0)
        float current_threshold = threshold;
        bool alarm = t > current_threshold;
        if (alarm) {
            AlarmEvent event = {t, current_threshold, millis()};
            if (xQueueSend(alarm_queue, &event, 0) != pdTRUE) {
                Serial.println("[periodic] coada de alarme este plină, eveniment pierdut");
            }
        }

        // perioada se citește la fiecare job (poate fi schimbată cu SET_INTERVAL)
        uint32_t period = period_ms;
        Serial.printf("[periodic] job #%lu  L = %lu ms  T = %lu ms  temperatura = %.2f%s\n",
                      (unsigned long)k++, (unsigned long)lateness_ms, (unsigned long)period, t,
                      alarm ? "  -> eveniment de alarmă" : "");

        // așteaptă până la r_{k+1} = r_k + T și actualizează release
        xTaskDelayUntil(&release, pdMS_TO_TICKS(period));
    }
}

// TASK SPORADIC: impune intervalul minim între sosiri MIN_INTERARRIVAL_MS.
void sporadic_task(void* arg) {
    bool has_release = false;   // a existat deja o alarmă acceptată?
    uint32_t last_release = 0;  // sosirea ultimei alarme acceptate (millis())
    AlarmEvent event;
    for (;;) {
        if (xQueueReceive(alarm_queue, &event, portMAX_DELAY) != pdTRUE) {
            continue;
        }
        // intervalul se măsoară între sosiri, față de ultima alarmă acceptată;
        // diferența fără semn rămâne corectă și când millis() trece prin 0
        uint32_t since_last = event.arrival_ms - last_release;
        if (has_release && since_last < MIN_INTERARRIVAL_MS) {
            Serial.printf("[sporadic] alarmă RESPINSĂ: temperatura = %.2f, au trecut doar %lu ms (interval minim %lu ms)\n",
                          event.temperature, (unsigned long)since_last, (unsigned long)MIN_INTERARRIVAL_MS);
            continue;
        }
        has_release = true;
        last_release = event.arrival_ms;

        char message[96];
        snprintf(message, sizeof(message), "%s;%lld;%.2f;%.2f",
                 DEVICE_ID, (long long)epoch_ms(), event.temperature, event.threshold);
        mqtt_publish("alarm", message);
        Serial.printf("[sporadic] alarmă publicată: temperatura = %.2f, prag = %.2f, R = %lu ms\n",
                      event.temperature, event.threshold, (unsigned long)(millis() - event.arrival_ms));
    }
}

// Întreg zecimal, tot textul; false dacă nu este un număr valid.
static bool parse_long(const char* text, long* value) {
    char* end;
    errno = 0;
    long v = strtol(text, &end, 10);
    if (end == text || *end != '\0' || errno == ERANGE) {
        return false;
    }
    *value = v;
    return true;
}

// Număr zecimal finit (nu NaN sau infinit), tot textul.
static bool parse_float(const char* text, float* value) {
    char* end;
    errno = 0;
    float v = strtof(text, &end);
    if (end == text || *end != '\0' || errno == ERANGE || !isfinite(v)) {
        return false;
    }
    *value = v;
    return true;
}

// Execută o comandă și scrie în result confirmarea: "OK ..." sau "ERROR <motiv>".
static void execute(char* line, char* result, size_t size) {
    char* save = nullptr;
    const char* name = strtok_r(line, " \t\r\n", &save);
    const char* param = strtok_r(nullptr, " \t\r\n", &save);
    const char* extra = strtok_r(nullptr, " \t\r\n", &save);

    if (name == nullptr) {
        snprintf(result, size, "ERROR comandă vidă");
    } else if (strcmp(name, "SET_INTERVAL") == 0) {
        long ms;
        if (param == nullptr || extra != nullptr) {
            snprintf(result, size, "ERROR format corect: SET_INTERVAL <ms>");
        } else if (!parse_long(param, &ms)) {
            snprintf(result, size, "ERROR nu este un număr întreg: %s", param);
        } else if (ms <= 0) {
            snprintf(result, size, "ERROR intervalul trebuie să fie pozitiv: %ld", ms);
        } else {
            period_ms = (uint32_t)ms;
            snprintf(result, size, "OK SET_INTERVAL %ld", ms);
        }
    } else if (strcmp(name, "SET_THRESHOLD") == 0) {
        float value;
        if (param == nullptr || extra != nullptr) {
            snprintf(result, size, "ERROR format corect: SET_THRESHOLD <valoare>");
        } else if (!parse_float(param, &value)) {
            snprintf(result, size, "ERROR nu este un număr: %s", param);
        } else {
            threshold = value;
            snprintf(result, size, "OK SET_THRESHOLD %.2f", value);
        }
    } else if (strcmp(name, "RESET") == 0) {
        if (param != nullptr) {
            snprintf(result, size, "ERROR format corect: RESET");
        } else {
            // senzorul intern nu se poate reseta: RESET readuce perioada și pragul inițiale
            period_ms = PERIOD_MS_INITIAL;
            threshold = THRESHOLD_INITIAL;
            snprintf(result, size, "OK RESET");
        }
    } else if (strcmp(name, "STATUS") == 0) {
        if (param != nullptr) {
            snprintf(result, size, "ERROR format corect: STATUS");
        } else {
            snprintf(result, size, "OK STATUS interval=%lu threshold=%.2f",
                     (unsigned long)period_ms, threshold);
        }
    } else {
        snprintf(result, size, "ERROR comandă necunoscută: %s", name);
    }
}

// TASK APERIODIC: fiecare comandă din coadă eliberează un job.
void aperiodic_task(void* arg) {
    Command command;
    for (;;) {
        if (xQueueReceive(command_queue, &command, portMAX_DELAY) != pdTRUE) {
            continue;
        }
        char line[COMMAND_MAX_LEN];
        memcpy(line, command.text, sizeof(line));   // strtok_r modifică textul
        char result[96];
        execute(line, result, sizeof(result));

        // confirmarea "deviceId;timestamp;text"; o comandă greșită nu oprește taskul
        char message[128];
        snprintf(message, sizeof(message), "%s;%lld;%s", DEVICE_ID, (long long)epoch_ms(), result);
        mqtt_publish("status", message);
        Serial.printf("[aperiodic] comanda '%s' -> %s\n", command.text, result);
    }
}

// Apelată de clientul MQTT pentru fiecare comandă primită (vezi connection.h).
// Rulează pe taskul clientului MQTT: doar copiază comanda în coadă, fără să se blocheze.
void command_received(const char* text) {
    Serial.printf("[mqtt] comandă primită: %s\n", text);
    Command command;
    snprintf(command.text, sizeof(command.text), "%s", text);   // copie, cu '\0' (trunchiată dacă e prea lungă)
    if (xQueueSend(command_queue, &command, 0) != pdTRUE) {
        Serial.println("[mqtt] coada de comenzi este plină, comandă pierdută");
    }
}

void setup() {
    Serial.begin(115200);
    // Fără așteptare la scriere: cu placa la USB, dar fără Serial Monitor deschis,
    // fiecare Serial.printf() ar aștepta până la 2 s să fie citit și ar întârzia
    // taskul care scrie. Așa, textul pe care nu-l citește nimeni se pierde.
    Serial.setTxTimeoutMs(0);
    uint32_t t = millis();
    while (!Serial && millis() - t < 3000) delay(10);  // așteptăm Serial Monitor, cel mult 3 s
    delay(200);
    Serial.println();
    Serial.printf("=== tema 02: STUDENT %s, DEVICE_ID %s ===\n", STUDENT, DEVICE_ID);

    wifi_connect();
    time_sync();

    // cozile se creează înainte de mqtt_start(): de acolo încolo pot sosi comenzi
    alarm_queue = xQueueCreate(ALARM_QUEUE_LENGTH, sizeof(AlarmEvent));
    command_queue = xQueueCreate(COMMAND_QUEUE_LENGTH, sizeof(Command));
    if (alarm_queue == nullptr || command_queue == nullptr) {
        Serial.println("eroare: cozile nu au putut fi create");
        for (;;) delay(1000);
    }

    mqtt_start();

    // taskurile pornesc după mqtt_start(), ca primele mesaje publicate să nu se piardă
    xTaskCreate(periodic_task, "periodic", TASK_STACK, nullptr, PRIORITY_PERIODIC, nullptr);
    xTaskCreate(sporadic_task, "sporadic", TASK_STACK, nullptr, PRIORITY_SPORADIC, nullptr);
    xTaskCreate(aperiodic_task, "aperiodic", TASK_STACK, nullptr, PRIORITY_APERIODIC, nullptr);
}

void loop() {
    // Totul se face în taskuri: loop() nu are nimic de făcut.
    delay(1000);
}
