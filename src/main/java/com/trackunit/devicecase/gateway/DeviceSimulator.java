package com.trackunit.devicecase.gateway;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * In-process fake of the device fleet. Implements both {@link DeviceGateway} and {@link DeviceDirectory}.
 *
 * <p>Usage:
 * <pre>
 *   DeviceSimulator sim = DeviceSimulator.builder().build();               // real-ish timings
 *   DeviceSimulator fast = DeviceSimulator.builder().timeScale(0.01).seed(42).build(); // for tests
 * </pre>
 *
 * <p>{@code timeScale} multiplies every delay. 1.0 means devices answer in roughly 0.2 to 4 seconds
 * and slow devices take several minutes. 0.01 makes everything 100 times faster.
 *
 * <p>The settings the firmware team supports today:
 * <pre>
 *   operatingMode             ALWAYS_ON | POWER_SAVE | DEEP_SLEEP   TU600, TU700
 *   reportingIntervalSeconds  integer 30 to 3600                    TU600, TU700, GW200
 *   input1OffsetHours         integer 0 to 99999                    TU600, TU700
 * </pre>
 *
 * <p>Please don't change the behaviour of this class in the version you hand in. You may wrap it,
 * configure it through the builder, and read it as much as you like.
 *
 * <p>All data is fictional. No real customers or devices.
 */
public final class DeviceSimulator implements DeviceGateway, DeviceDirectory, AutoCloseable {

    private static final Set<String> OPERATING_MODES = Set.of("ALWAYS_ON", "POWER_SAVE", "DEEP_SLEEP");

    private final Map<String, DeviceInfo> devices;
    private final Map<String, Map<String, String>> reported;
    private final List<Consumer<DeviceAck>> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService scheduler;
    private final Random random;
    private final double timeScale;
    private final double gatewayFailureRate;
    private final double deviceBusyRate;

    private DeviceSimulator(Builder b) {
        this.timeScale = b.timeScale;
        this.gatewayFailureRate = b.gatewayFailureRate;
        this.deviceBusyRate = b.deviceBusyRate;
        this.random = new Random(b.seed);
        this.scheduler = Executors.newScheduledThreadPool(4, r -> {
            Thread t = new Thread(r, "device-simulator");
            t.setDaemon(true);
            return t;
        });
        Map<String, DeviceInfo> d = new LinkedHashMap<>();
        Map<String, Map<String, String>> s = new ConcurrentHashMap<>();
        load(b.csv != null ? b.csv : DeviceSimulator.class.getResourceAsStream("/devices.csv"), d, s);
        this.devices = Collections.unmodifiableMap(d);
        this.reported = s;
    }

    public static Builder builder() {
        return new Builder();
    }

    // ---------------------------------------------------------------- DeviceDirectory

    @Override
    public Optional<DeviceInfo> findDevice(String serialNumber) {
        return Optional.ofNullable(devices.get(serialNumber));
    }

    @Override
    public List<DeviceInfo> listDevices(String accountId) {
        return devices.values().stream()
                .filter(d -> d.accountId().equals(accountId))
                .collect(Collectors.toList());
    }

    // ---------------------------------------------------------------- DeviceGateway

    @Override
    public String send(String serialNumber, String settingKey, String value) {
        DeviceInfo device = devices.get(serialNumber);
        if (device == null) {
            throw new IllegalArgumentException("Unknown device " + serialNumber);
        }
        if (nextDouble() < gatewayFailureRate) {
            throw new GatewayUnavailableException("Device gateway unavailable, try again");
        }
        String commandId = UUID.randomUUID().toString();
        long n = Long.parseLong(serialNumber);

        if (n % 41 == 0) {
            return commandId; // offline: this device never answers
        }

        long delayMs = (n % 31 == 0)
                ? between(150_000, 300_000)   // slow device: answers after minutes
                : between(200, 4_000);

        schedule(delayMs, () -> answer(commandId, device, settingKey, value));
        if (n % 19 == 0) {
            // at-least-once delivery: this device's ack arrives twice
            schedule(delayMs + between(500, 5_000), () -> redeliverLastAck(commandId));
        }
        return commandId;
    }

    @Override
    public void onAck(Consumer<DeviceAck> listener) {
        listeners.add(listener);
    }

    @Override
    public Map<String, String> reportedSettings(String serialNumber) {
        Map<String, String> s = reported.get(serialNumber);
        if (s == null) {
            throw new IllegalArgumentException("Unknown device " + serialNumber);
        }
        return Map.copyOf(s);
    }

    // ---------------------------------------------------------------- test hooks

    /**
     * Change a setting directly on the device, as if a technician did it on site with a service tool.
     * Your service is not told about it. Handy in tests.
     */
    public void simulateLocalChange(String serialNumber, String settingKey, String value) {
        Map<String, String> s = reported.get(serialNumber);
        if (s == null) {
            throw new IllegalArgumentException("Unknown device " + serialNumber);
        }
        s.put(settingKey, value);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }

    // ---------------------------------------------------------------- internals

    private final Map<String, DeviceAck> lastAcks = new ConcurrentHashMap<>();

    private void answer(String commandId, DeviceInfo device, String key, String value) {
        String rejection = validate(device, key, value);
        if (rejection == null && nextDouble() < deviceBusyRate) {
            rejection = "DEVICE_BUSY";
        }
        DeviceAck ack;
        if (rejection != null) {
            ack = new DeviceAck(commandId, device.serialNumber(), key, AckStatus.REJECTED, null, rejection, Instant.now());
        } else {
            String applied = applied(device, key, value);
            reported.get(device.serialNumber()).put(key, applied);
            ack = new DeviceAck(commandId, device.serialNumber(), key, AckStatus.APPLIED, applied, null, Instant.now());
        }
        lastAcks.put(commandId, ack);
        deliver(ack);
    }

    private void redeliverLastAck(String commandId) {
        DeviceAck ack = lastAcks.get(commandId);
        if (ack != null) {
            deliver(ack);
        }
    }

    private void deliver(DeviceAck ack) {
        for (Consumer<DeviceAck> l : listeners) {
            try {
                l.accept(ack);
            } catch (RuntimeException e) {
                System.err.println("[device-simulator] listener threw, ack lost for that listener: " + ack + " " + e);
            }
        }
    }

    private static String validate(DeviceInfo device, String key, String value) {
        boolean tu = device.model().startsWith("TU");
        switch (key) {
            case "operatingMode":
                if (!tu) return "SETTING_NOT_SUPPORTED";
                if (!OPERATING_MODES.contains(value)) return "INVALID_VALUE";
                if (value.equals("DEEP_SLEEP") && device.model().equals("TU600")
                        && compareVersions(device.firmwareVersion(), "65.10") < 0) {
                    return "UNSUPPORTED_BY_FIRMWARE";
                }
                return null;
            case "reportingIntervalSeconds":
                return intInRange(value, 30, 3600) ? null : "INVALID_VALUE";
            case "input1OffsetHours":
                if (!tu) return "SETTING_NOT_SUPPORTED";
                return intInRange(value, 0, 99_999) ? null : "INVALID_VALUE";
            default:
                return "UNKNOWN_SETTING";
        }
    }

    /** What the device actually applies. Not always what you asked for. */
    private static String applied(DeviceInfo device, String key, String value) {
        if (key.equals("reportingIntervalSeconds") && device.model().equals("GW200")) {
            return String.valueOf(Math.max(60, Integer.parseInt(value.trim())));
        }
        return value.trim();
    }

    private static boolean intInRange(String value, int min, int max) {
        try {
            int v = Integer.parseInt(value.trim());
            return v >= min && v <= max;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static int compareVersions(String a, String b) {
        String[] pa = a.split("\\."), pb = b.split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            int x = i < pa.length ? Integer.parseInt(pa[i]) : 0;
            int y = i < pb.length ? Integer.parseInt(pb[i]) : 0;
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }

    private void schedule(long delayMs, Runnable r) {
        scheduler.schedule(r, Math.max(1, (long) (delayMs * timeScale)), TimeUnit.MILLISECONDS);
    }

    private long between(long min, long max) {
        synchronized (random) {
            return min + (long) (random.nextDouble() * (max - min));
        }
    }

    private double nextDouble() {
        synchronized (random) {
            return random.nextDouble();
        }
    }

    private static void load(InputStream in, Map<String, DeviceInfo> d, Map<String, Map<String, String>> s) {
        if (in == null) {
            throw new IllegalStateException("devices.csv not found on the classpath");
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String[] header = r.readLine().split(",", -1);
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isBlank()) continue;
                String[] c = line.split(",", -1);
                DeviceInfo info = new DeviceInfo(c[0], c[1], c[2], c[3]);
                d.put(info.serialNumber(), info);
                Map<String, String> settings = new ConcurrentHashMap<>();
                for (int i = 4; i < header.length; i++) {
                    if (!c[i].isEmpty()) settings.put(header[i], c[i]);
                }
                s.put(info.serialNumber(), settings);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static final class Builder {
        private double timeScale = 1.0;
        private long seed = System.nanoTime();
        private double gatewayFailureRate = 0.05;
        private double deviceBusyRate = 0.05;
        private InputStream csv;

        /** Multiplies every delay. 0.01 is 100 times faster. Default 1.0 */
        public Builder timeScale(double timeScale) { this.timeScale = timeScale; return this; }
        /** Fix the random seed for repeatable runs. */
        public Builder seed(long seed) { this.seed = seed; return this; }
        /** Probability that send() throws GatewayUnavailableException. Default 0.05 */
        public Builder gatewayFailureRate(double rate) { this.gatewayFailureRate = rate; return this; }
        /** Probability that a valid command is rejected with DEVICE_BUSY. Default 0.05 */
        public Builder deviceBusyRate(double rate) { this.deviceBusyRate = rate; return this; }
        /** Use another device list than the bundled devices.csv. */
        public Builder devicesCsv(InputStream csv) { this.csv = csv; return this; }

        public DeviceSimulator build() { return new DeviceSimulator(this); }
    }
}
