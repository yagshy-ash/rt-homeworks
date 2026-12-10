package ssatr.device;

import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * TASK PERIODIC, cu perioada T = periodMs: fiecare job citește senzorul și
 * publică valoarea pe topic-ul de telemetrie.
 *
 * Dacă temperatura depășește pragul, taskul NU tratează el alarma, ci doar
 * semnalează un eveniment în coada alarmEvents. Alarma este tratată de
 * taskul sporadic.
 */
public class PeriodicTelemetryTask implements Runnable {

    private final String deviceId;
    private final TemperatureSensor sensor;
    private final MqttConnection mqtt;
    private final BlockingQueue<AlarmEvent> alarmEvents;

    // volatile: sunt citite aici, dar modificate de taskul aperiodic (alt thread)
    private volatile long periodMs = 2000;
    private volatile double threshold = 28.0;

    public PeriodicTelemetryTask(String deviceId, TemperatureSensor sensor, MqttConnection mqtt,
                                 BlockingQueue<AlarmEvent> alarmEvents) {
        this.deviceId = deviceId;
        this.sensor = sensor;
        this.mqtt = mqtt;
        this.alarmEvents = alarmEvents;
    }

    @Override
    public void run() {
        // r_0: prima eliberare este chiar acum; grila folosește timpul monoton
        long release = System.nanoTime();
        long k = 0;

        while (true) {
            // s_k: pornirea jobului k; întârzierea față de grilă L_k = s_k - r_k
            long start = System.nanoTime();
            double latenessMs = (start - release) / 1_000_000.0;

            double t = sensor.read();
            String message = deviceId + ";" + System.currentTimeMillis() + ";"
                    + String.format(Locale.US, "%.2f", t);
            mqtt.publish(Config.telemetryTopic(deviceId), message);

            // alarma nu se tratează aici: doar semnalăm evenimentul taskului sporadic,
            // împreună cu pragul depășit și momentul sosirii
            double currentThreshold = threshold;
            boolean alarm = t > currentThreshold;
            if (alarm) {
                alarmEvents.offer(new AlarmEvent(t, currentThreshold, System.nanoTime()));
            }

            // perioada se citește la fiecare job (poate fi schimbată cu SET_INTERVAL)
            long period = periodMs;
            System.out.printf(Locale.US, "[periodic] job #%d  L = %.3f ms  T = %d ms  temperatura = %.2f%s%n",
                    k, latenessMs, period, t, alarm ? "  -> eveniment de alarmă" : "");

            // așteptare absolută: r_{k+1} = r_k + T, apoi așteptăm doar cât a mai rămas
            release += TimeUnit.MILLISECONDS.toNanos(period);
            k++;
            long remaining = release - System.nanoTime();
            if (remaining > 0) {
                try {
                    TimeUnit.NANOSECONDS.sleep(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    public void setPeriodMs(long periodMs) {
        this.periodMs = periodMs;
    }

    public void setThreshold(double threshold) {
        this.threshold = threshold;
    }

    public long getPeriodMs() {
        return periodMs;
    }

    public double getThreshold() {
        return threshold;
    }
}
