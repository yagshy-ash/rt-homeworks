package ssatr.device;

/**
 * Un eveniment de alarmă, pus de taskul periodic în coada alarmEvents și
 * preluat de taskul sporadic.
 *
 * @param temperature  temperatura care a depășit pragul
 * @param threshold    pragul în vigoare în momentul detectării; este transmis
 *                     împreună cu temperatura, ca alarma publicată să conțină
 *                     exact pragul depășit, chiar dacă între timp sosește
 *                     o comandă SET_THRESHOLD
 * @param arrivalNanos momentul sosirii evenimentului (System.nanoTime()),
 *                     folosit pentru intervalul minim între sosiri
 */
public record AlarmEvent(double temperature, double threshold, long arrivalNanos) {
}
