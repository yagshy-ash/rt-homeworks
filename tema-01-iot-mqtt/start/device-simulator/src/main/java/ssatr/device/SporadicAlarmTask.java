package ssatr.device;

import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * TASK SPORADIC: tratează alarmele de temperatură.
 *
 * Evenimentele sosesc în coada alarmEvents (puse de taskul periodic).
 * Intervalul minim între sosiri este MIN_INTERARRIVAL_MS: între două eliberări
 * ale taskului (două alarme publicate) trebuie să treacă cel puțin atât.
 * Intervalul este impus de cod: evenimentele care sosesc mai des sunt
 * respinse, ca să nu fie inundat brokerul.
 */
public class SporadicAlarmTask implements Runnable {

    static final long MIN_INTERARRIVAL_MS = 5000;

    private final String deviceId;
    private final MqttConnection mqtt;
    private final BlockingQueue<AlarmEvent> alarmEvents;

    public SporadicAlarmTask(String deviceId, MqttConnection mqtt, BlockingQueue<AlarmEvent> alarmEvents) {
        this.deviceId = deviceId;
        this.mqtt = mqtt;
        this.alarmEvents = alarmEvents;
    }

    @Override
    public void run() {
        long minInterarrivalNanos = TimeUnit.MILLISECONDS.toNanos(MIN_INTERARRIVAL_MS);
        boolean hasRelease = false;   // a existat deja o alarmă acceptată?
        long lastRelease = 0;         // sosirea ultimei alarme acceptate (System.nanoTime())

        while (true) {
            AlarmEvent event;
            try {
                event = alarmEvents.take();   // blocat până sosește un eveniment
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }

            // intervalul minim se măsoară între sosiri, față de ultima alarmă acceptată
            long sinceLast = event.arrivalNanos() - lastRelease;
            if (hasRelease && sinceLast < minInterarrivalNanos) {
                System.out.printf(Locale.US,
                        "[sporadic] alarmă RESPINSĂ: temperatura = %.2f, au trecut doar %d ms (interval minim %d ms)%n",
                        event.temperature(), TimeUnit.NANOSECONDS.toMillis(sinceLast), MIN_INTERARRIVAL_MS);
                continue;
            }
            hasRelease = true;
            lastRelease = event.arrivalNanos();

            // jobul: publicarea alarmei "deviceId;timestamp;temperatura;prag"
            String message = deviceId + ";" + System.currentTimeMillis() + ";"
                    + String.format(Locale.US, "%.2f;%.2f", event.temperature(), event.threshold());
            mqtt.publish(Config.alarmTopic(deviceId), message);

            // timpul de răspuns R: de la sosirea evenimentului până la terminarea jobului
            double responseMs = (System.nanoTime() - event.arrivalNanos()) / 1_000_000.0;
            System.out.printf(Locale.US, "[sporadic] alarmă publicată: temperatura = %.2f, prag = %.2f, R = %.3f ms%n",
                    event.temperature(), event.threshold(), responseMs);
        }
    }
}
