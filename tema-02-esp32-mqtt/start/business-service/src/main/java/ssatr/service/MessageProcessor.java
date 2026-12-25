package ssatr.service;

import java.util.Locale;
import java.util.concurrent.BlockingQueue;

/**
 * Preia mesajele de un anumit tip ("telemetry", "alarm" sau "status") din coada
 * inbox, le salvează și actualizează dashboard-ul.
 *
 * Formatul mesajelor (câmpuri separate prin ";"):
 *   telemetry:  deviceId;timestamp;temperatura
 *   alarm:      deviceId;timestamp;temperatura;prag
 *   status:     deviceId;timestamp;text
 */
public class MessageProcessor implements Runnable {

    private final String kind;
    private final BlockingQueue<String> inbox;
    private final CsvStorage storage;
    private final Dashboard dashboard;

    public MessageProcessor(String kind, BlockingQueue<String> inbox, CsvStorage storage, Dashboard dashboard) {
        this.kind = kind;
        this.inbox = inbox;
        this.storage = storage;
        this.dashboard = dashboard;
    }

    @Override
    public void run() {
        while (true) {
            String message;
            try {
                message = inbox.take();   // blocat până sosește un mesaj
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }

            // fiecare mesaj primit se salvează exact cum a sosit
            storage.append(kind, message);

            // un mesaj greșit nu trebuie să oprească thread-ul
            try {
                process(message);
            } catch (IllegalArgumentException e) {
                System.out.println("[" + kind + "] mesaj ignorat, format invalid (" + e.getMessage() + "): " + message);
            }
        }
    }

    /** Verifică formatul mesajului și actualizează dashboard-ul; aruncă IllegalArgumentException dacă formatul e greșit. */
    private void process(String message) {
        switch (kind) {
            case "telemetry": {
                // deviceId;timestamp;temperatura
                String[] f = fields(message, 3);
                double temperature = Double.parseDouble(f[2]);
                dashboard.updateTelemetry(f[0], temperature);
                break;
            }
            case "alarm": {
                // deviceId;timestamp;temperatura;prag
                String[] f = fields(message, 4);
                double temperature = Double.parseDouble(f[2]);
                double threshold = Double.parseDouble(f[3]);
                dashboard.updateAlarm(f[0]);
                System.out.printf(Locale.US, "[ALARMĂ] %s: temperatura %.2f a depășit pragul %.2f%n",
                        f[0], temperature, threshold);
                break;
            }
            case "status": {
                // deviceId;timestamp;text
                String[] f = fields(message, 3);
                dashboard.updateStatus(f[0]);
                System.out.println("[CONFIRMARE] " + f[0] + ": " + f[2]);
                break;
            }
            default:
                throw new IllegalArgumentException("tip de mesaj necunoscut: " + kind);
        }
    }

    /** Împarte mesajul în exact n câmpuri și verifică deviceId-ul și timestamp-ul. */
    private static String[] fields(String message, int n) {
        String[] f = message.split(";", n);
        if (f.length != n) {
            throw new IllegalArgumentException("se așteptau " + n + " câmpuri");
        }
        if (f[0].isEmpty()) {
            throw new IllegalArgumentException("lipsește deviceId");
        }
        Long.parseLong(f[1]);   // timestamp-ul trebuie să fie un număr întreg
        return f;
    }
}
