package org.fable.util;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@UtilityClass
public class UnrarHelper {

    private static final String UNRAR_BIN_ENV = "BOOKLORE_UNRAR_BIN";
    private static final String DEFAULT_UNRAR_BIN = "unrar";
    private static final int DEFAULT_PROCESS_TIMEOUT_SECONDS = 120;
    private static final int MAX_STDERR_CAPTURE_BYTES = 8192;
    static volatile int processTimeoutSeconds = DEFAULT_PROCESS_TIMEOUT_SECONDS;
    private static volatile Boolean cachedAvailability;

    private static final ScheduledExecutorService WATCHDOG_EXECUTOR = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "unrar-timeout-watchdog");
        t.setDaemon(true);
        return t;
    });

    public static boolean isAvailable() {
        if (cachedAvailability != null) {
            return cachedAvailability;
        }
        synchronized (UnrarHelper.class) {
            if (cachedAvailability != null) {
                return cachedAvailability;
            }
            Process process = null;
            ScheduledFuture<?> watchdog = null;
            try {
                process = new ProcessBuilder(getUnrarBin())
                        .redirectErrorStream(true)
                        .start();
                closeStdinQuietly(process);
                AtomicBoolean timedOut = new AtomicBoolean(false);
                Process procRef = process;
                watchdog = WATCHDOG_EXECUTOR.schedule(() -> {
                    timedOut.set(true);
                    procRef.destroyForcibly();
                }, 5, TimeUnit.SECONDS);
                try (InputStream is = process.getInputStream()) {
                    is.readAllBytes();
                }
                boolean finished = process.waitFor(5, TimeUnit.SECONDS) && !timedOut.get();
                cachedAvailability = finished;
            } catch (Exception e) {
                log.debug("unrar binary not available: {}", e.getMessage());
                cachedAvailability = false;
            } finally {
                if (watchdog != null) watchdog.cancel(false);
                destroyForciblyQuietly(process);
            }
            if (cachedAvailability) {
                log.info("unrar CLI detected, RAR5 fallback enabled");
            }
            return cachedAvailability;
        }
    }

    public static List<String> listEntries(Path rarPath) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(
                getUnrarBin(), "lb", "-p-", "--", rarPath.toAbsolutePath().toString()
        );
        pb.redirectErrorStream(true);
        Process process = pb.start();
        closeStdinQuietly(process);

        AtomicBoolean timedOut = new AtomicBoolean(false);
        ScheduledFuture<?> watchdog = scheduleWatchdog(process, timedOut);
        String output;
        try {
            try (InputStream is = process.getInputStream()) {
                output = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
            int exitCode = awaitProcess(process, timedOut, "unrar list timed out for: " + rarPath, "unrar list interrupted");
            if (exitCode != 0) {
                throw new IOException("unrar list failed (exit " + exitCode + ") for: " + rarPath);
            }
        } finally {
            watchdog.cancel(false);
            destroyForciblyQuietly(process);
        }
        return Arrays.stream(output.split("\n"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    public static void extractEntry(Path rarPath, String entryName, OutputStream out) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(
                getUnrarBin(), "p", "-inul", "-p-", "--", rarPath.toAbsolutePath().toString(), entryName
        );
        pb.redirectErrorStream(false);
        Process process = pb.start();
        closeStdinQuietly(process);

        AtomicBoolean timedOut = new AtomicBoolean(false);
        ScheduledFuture<?> watchdog = scheduleWatchdog(process, timedOut);
        ByteArrayOutputStream stderrCapture = new ByteArrayOutputStream();
        Thread stderrDrainer = Thread.ofVirtual().name("unrar-stderr-drain").start(() -> {
            try (InputStream err = process.getErrorStream()) {
                byte[] buf = new byte[4096];
                int read;
                while ((read = err.read(buf)) != -1) {
                    if (stderrCapture.size() < MAX_STDERR_CAPTURE_BYTES) {
                        int toWrite = Math.min(read, MAX_STDERR_CAPTURE_BYTES - stderrCapture.size());
                        stderrCapture.write(buf, 0, toWrite);
                    }
                }
            } catch (IOException ignored) {
                // Process closed or terminated
            }
        });
        try {
            try (InputStream is = process.getInputStream()) {
                is.transferTo(out);
            }
            int exitCode = awaitProcess(process, timedOut,
                    "unrar extract timed out for entry: " + entryName, "unrar extract interrupted");
            try {
                stderrDrainer.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (exitCode != 0) {
                String errText = stderrCapture.toString(StandardCharsets.UTF_8).trim();
                String suffix = errText.isEmpty() ? "" : " (" + errText + ")";
                throw new IOException("unrar extract failed (exit " + exitCode + ") for entry: " + entryName + suffix);
            }
        } finally {
            watchdog.cancel(false);
            destroyForciblyQuietly(process);
        }
    }

    public static byte[] extractEntryBytes(Path rarPath, String entryName) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        extractEntry(rarPath, entryName, baos);
        return baos.toByteArray();
    }

    public static void extractAll(Path rarPath, Path targetDir) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(
                getUnrarBin(), "x", "-o+", "-p-", "-y", "-ol-", "--",
                rarPath.toAbsolutePath().toString(), targetDir.toAbsolutePath() + "/"
        );
        pb.redirectErrorStream(true);
        Process process = pb.start();
        closeStdinQuietly(process);

        AtomicBoolean timedOut = new AtomicBoolean(false);
        ScheduledFuture<?> watchdog = scheduleWatchdog(process, timedOut);
        try {
            try (InputStream is = process.getInputStream()) {
                is.readAllBytes();
            }
            int exitCode = awaitProcess(process, timedOut,
                    "unrar extractAll timed out for: " + rarPath, "unrar extractAll interrupted");
            if (exitCode != 0) {
                throw new IOException("unrar extractAll failed (exit " + exitCode + ") for: " + rarPath);
            }
        } finally {
            watchdog.cancel(false);
            destroyForciblyQuietly(process);
        }
    }

    private static ScheduledFuture<?> scheduleWatchdog(Process process, AtomicBoolean timedOut) {
        return WATCHDOG_EXECUTOR.schedule(() -> {
            timedOut.set(true);
            process.destroyForcibly();
        }, processTimeoutSeconds, TimeUnit.SECONDS);
    }

    private static int awaitProcess(Process process, AtomicBoolean timedOut, String timeoutMessage, String interruptedMessage) throws IOException {
        try {
            boolean finished = process.waitFor(processTimeoutSeconds, TimeUnit.SECONDS);
            if (!finished || timedOut.get()) {
                process.destroyForcibly();
                throw new IOException(timeoutMessage);
            }
            return process.exitValue();
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException(interruptedMessage, e);
        }
    }

    private static void closeStdinQuietly(Process process) {
        try {
            process.getOutputStream().close();
        } catch (IOException ignored) {
            // Best-effort EOF on stdin
        }
    }

    private static void destroyForciblyQuietly(Process process) {
        if (process != null && process.isAlive()) {
            process.destroyForcibly();
        }
    }

    private static String getUnrarBin() {
        String env = System.getenv("FABLE_UNRAR_BIN");
        if (env == null || env.isBlank()) {
            env = System.getenv(UNRAR_BIN_ENV);
        }
        return (env != null && !env.isBlank()) ? env : DEFAULT_UNRAR_BIN;
    }
}
