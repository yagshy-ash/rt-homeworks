package ssatr.device;

import java.util.Locale;
import java.util.concurrent.BlockingQueue;

/**
 * TASK APERIODIC: execută comenzile primite de la business service.
 *
 * Comenzile sosesc oricând, pe MQTT, fără un interval minim între ele, și sunt
 * puse în coada commands. Fiecare comandă eliberează un job al taskului.
 * Comenzi care trebuie suportate:
 *
 *   SET_INTERVAL <ms>       schimbă perioada T a taskului periodic
 *   SET_THRESHOLD <valoare> schimbă pragul de alarmă
 *   RESET                   readuce senzorul la valoarea inițială
 *   STATUS                  raportează perioada și pragul curente
 *
 * După executarea fiecărei comenzi, device-ul publică pe Config.statusTopic(deviceId)
 * o confirmare: "deviceId;timestamp;text", de exemplu
 * "device-1;1727600000000;OK SET_INTERVAL 1000".
 */
public class AperiodicCommandTask implements Runnable {

    private final String deviceId;
    private final TemperatureSensor sensor;
    private final MqttConnection mqtt;
    private final BlockingQueue<String> commands;
    private final PeriodicTelemetryTask periodic;

    public AperiodicCommandTask(String deviceId, TemperatureSensor sensor, MqttConnection mqtt,
                                BlockingQueue<String> commands, PeriodicTelemetryTask periodic) {
        this.deviceId = deviceId;
        this.sensor = sensor;
        this.mqtt = mqtt;
        this.commands = commands;
        this.periodic = periodic;
    }

    @Override
    public void run() {
        while (true) {
            String command;
            try {
                command = commands.take();   // blocat până sosește o comandă
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }

            // jobul: executarea comenzii; o comandă greșită nu oprește taskul
            String result;
            try {
                result = execute(command.trim());
            } catch (IllegalArgumentException e) {
                result = "ERROR " + e.getMessage();
            }

            // confirmarea "deviceId;timestamp;text"
            mqtt.publish(Config.statusTopic(deviceId), deviceId + ";" + System.currentTimeMillis() + ";" + result);
            System.out.println("[aperiodic] comanda '" + command + "' -> " + result);
        }
    }

    /** Execută o comandă și întoarce textul confirmării; aruncă IllegalArgumentException dacă e greșită. */
    private String execute(String command) {
        String[] parts = command.split("\\s+");
        switch (parts[0]) {
            case "SET_INTERVAL": {
                long ms = parseLong(parameter(parts, "SET_INTERVAL <ms>"));
                if (ms <= 0) {
                    throw new IllegalArgumentException("intervalul trebuie să fie pozitiv: " + ms);
                }
                periodic.setPeriodMs(ms);
                return "OK SET_INTERVAL " + ms;
            }
            case "SET_THRESHOLD": {
                double value = parseDouble(parameter(parts, "SET_THRESHOLD <valoare>"));
                periodic.setThreshold(value);
                return String.format(Locale.US, "OK SET_THRESHOLD %.2f", value);
            }
            case "RESET":
                noParameter(parts, "RESET");
                sensor.reset();
                return "OK RESET";
            case "STATUS":
                noParameter(parts, "STATUS");
                return String.format(Locale.US, "OK STATUS interval=%d threshold=%.2f",
                        periodic.getPeriodMs(), periodic.getThreshold());
            default:
                throw new IllegalArgumentException("comandă necunoscută: " + command);
        }
    }

    private static String parameter(String[] parts, String usage) {
        if (parts.length != 2) {
            throw new IllegalArgumentException("format corect: " + usage);
        }
        return parts[1];
    }

    private static void noParameter(String[] parts, String usage) {
        if (parts.length != 1) {
            throw new IllegalArgumentException("format corect: " + usage);
        }
    }

    private static long parseLong(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("nu este un număr întreg: " + text);
        }
    }

    private static double parseDouble(String text) {
        try {
            double value = Double.parseDouble(text);
            if (Double.isNaN(value) || Double.isInfinite(value)) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("nu este un număr: " + text);
        }
    }
}
