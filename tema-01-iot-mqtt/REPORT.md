# Tema 01 – Report

Student: Yagshygeldi Ashyrov · MQTT prefix: `ssatr/yagshy-ashyrov/`

## How to run

```bash
cd start/business-service && mvn -q compile exec:java
cd start/device-simulator && mvn -q compile exec:java -Dexec.args="device-1"   # more devices: device-2, ...
```

In the business-service console: `show`, `device-1 SET_INTERVAL 1000`, `device-1 SET_THRESHOLD 25`, `device-1 RESET`, `device-1 STATUS`.

## Device tasks

- **Periodic (`PeriodicTelemetryTask`)**: releases follow the grid r(k+1) = r(k) + T, measured with `System.nanoTime()`. After each job the task sleeps only until the next release (absolute wait), so the period does not drift. `periodMs` is read once per job, so a `SET_INTERVAL` takes effect from the next release. If a job overruns, the next one starts immediately and the grid is kept. Each job logs its lateness L = s − r.
- **Sporadic (`SporadicAlarmTask`)**: the minimum inter-arrival time (5000 ms) is measured between event arrival times, relative to the last *accepted* alarm. Rejected events are logged and do not move the reference. Each published alarm logs its response time R.
- **Aperiodic (`AperiodicCommandTask`)**: executes `SET_INTERVAL`, `SET_THRESHOLD`, `RESET` and `STATUS` and publishes `OK ...` on `status`. Unknown commands, missing parameters and invalid values (non-numeric, interval ≤ 0, NaN) produce `ERROR <reason>`, and the task keeps running.

## Design decision: where the alarm threshold comes from

The threshold is **sent together with the temperature**. The alarm queue carries `AlarmEvent(temperature, threshold, arrivalNanos)` instead of a `Double`.

- The published alarm contains exactly the threshold that was exceeded, even if a `SET_THRESHOLD` arrives between detection and publication. Reading it from `PeriodicTelemetryTask` at publication time could report a threshold the temperature never exceeded.
- The arrival time is recorded when the event is detected, so the inter-arrival check uses arrival times, as in the task model, rather than the moment the event leaves the queue.
- The sporadic task does not depend on the periodic task.

The only cost is changing the queue type in `DeviceSimulator`.

## Business service

- **`MessageProcessor`**: every received message is first stored in the CSV file exactly as it arrived, then validated (field count, deviceId, numeric fields). Invalid messages are logged and skipped, and the thread keeps running. Alarms and confirmations are printed immediately.
- **`Dashboard`**: a `TreeMap<deviceId, state>` with `synchronized` methods, because three processor threads update it and the console thread reads it. The age of the last message is measured with the service's own monotonic clock at reception, so it does not depend on the device's clock.
- **`CommandConsole`**: splits `<deviceId> <command>` and publishes the command to `<deviceId>/commands`. A line without a command, or a deviceId containing `+`, `#` or `/` (MQTT wildcards or a level separator), is rejected with an error message.

## Tests

- Two device instances ran in parallel and both appeared in `show`.
- All four commands were executed and confirmed. Invalid commands returned `ERROR ...` without stopping the task.
- With a threshold of 21 and T = 1000 ms, at most one alarm was published every 5 s and the others were rejected, including one at 4991 ms.
- Malformed messages published on the broker were logged and ignored.
- The lateness of the periodic task stayed below 0.4 ms, with no drift.

## Diagrams

See `diagrame/`: the component diagram, the two sequence diagrams (telemetry above the threshold → alarm; `SET_INTERVAL` → confirmation) and the timing diagram (~10 s).
