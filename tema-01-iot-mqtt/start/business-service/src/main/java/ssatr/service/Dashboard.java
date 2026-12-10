package ssatr.service;

import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * Ultima stare cunoscută a fiecărui device: ultima temperatură, momentul
 * ultimului mesaj, numărul de alarme etc.
 *
 * Este actualizată de thread-urile MessageProcessor și citită de CommandConsole,
 * deci accesul trebuie sincronizat.
 */
public class Dashboard {

    /** Starea unui device. */
    private static class DeviceState {
        double lastTemperature = Double.NaN;   // NaN: nu s-a primit încă telemetrie
        long lastMessageNanos;                 // sosirea ultimului mesaj, de orice tip (System.nanoTime())
        int alarms;
    }

    // cheia: deviceId; TreeMap ține device-urile sortate după ID în tabel.
    // Toate metodele sunt synchronized, deci un singur thread accesează harta la un moment dat.
    private final Map<String, DeviceState> devices = new TreeMap<>();

    /** Telemetrie primită: actualizează temperatura și momentul ultimului mesaj. */
    public synchronized void updateTelemetry(String deviceId, double temperature) {
        DeviceState state = stateOf(deviceId);
        state.lastTemperature = temperature;
    }

    /** Alarmă primită: crește numărul de alarme ale device-ului. */
    public synchronized void updateAlarm(String deviceId) {
        DeviceState state = stateOf(deviceId);
        state.alarms++;
    }

    /** Confirmare primită: actualizează doar momentul ultimului mesaj. */
    public synchronized void updateStatus(String deviceId) {
        stateOf(deviceId);
    }

    /** Starea device-ului (creată la primul mesaj), cu momentul ultimului mesaj actualizat. */
    private DeviceState stateOf(String deviceId) {
        DeviceState state = devices.computeIfAbsent(deviceId, id -> new DeviceState());
        state.lastMessageNanos = System.nanoTime();
        return state;
    }

    /** Afișează un tabel cu starea tuturor device-urilor. */
    public synchronized void print() {
        if (devices.isEmpty()) {
            System.out.println("(niciun device)");
            return;
        }
        System.out.printf("%-16s %8s   %-15s %6s%n", "DEVICE", "TEMP", "ULTIMUL MESAJ", "ALARME");
        long now = System.nanoTime();
        for (Map.Entry<String, DeviceState> entry : devices.entrySet()) {
            DeviceState state = entry.getValue();
            String temperature = Double.isNaN(state.lastTemperature)
                    ? "-" : String.format(Locale.US, "%.2f", state.lastTemperature);
            long ageSeconds = TimeUnit.NANOSECONDS.toSeconds(now - state.lastMessageNanos);
            System.out.printf("%-16s %8s   %-15s %6d%n",
                    entry.getKey(), temperature, "acum " + ageSeconds + " s", state.alarms);
        }
    }
}
