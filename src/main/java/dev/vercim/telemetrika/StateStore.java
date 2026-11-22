package dev.vercim.telemetrika;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class StateStore {
    private static final String VERSION = "1";
    private static final String RETRY_PREFIX = "retry_after.";
    // Some platforms release an existing lock if another channel for its file is closed.
    private static final Set<Path> HELD_IN_JVM = ConcurrentHashMap.newKeySet();

    private final Path directory;
    private final String projectKey;

    StateStore(Path stateDirectory, String projectId) {
        directory = stateDirectory.resolve("telemetrika");
        projectKey = key(projectId);
    }

    /** A separate lock file keeps the lock in place while the state file is atomically replaced. */
    Locked tryOpen() throws IOException {
        Path realDirectory = Files.createDirectories(directory).toRealPath();
        Path lockPath = realDirectory.resolve(projectKey + ".lock");
        if (!HELD_IN_JVM.add(lockPath)) {
            return null;
        }

        boolean handedOff = false;
        try {
            FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            try {
                FileLock lock = channel.tryLock();
                if (lock == null) {
                    return null;
                }
                Locked result = new Locked(lockPath, lock, realDirectory.resolve(projectKey + ".properties"));
                handedOff = true;
                return result;
            } catch (OverlappingFileLockException ex) {
                return null;
            } finally {
                if (!handedOff) {
                    channel.close();
                }
            }
        } finally {
            if (!handedOff) {
                HELD_IN_JVM.remove(lockPath);
            }
        }
    }

    static String key(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
    }

    record State(UUID installationId, Instant lastSuccess, Map<String, Instant> retryAfter) {
        State {
            retryAfter = Map.copyOf(retryAfter);
        }

        static State create() {
            return new State(UUID.randomUUID(), null, Map.of());
        }

        State afterAttempt(String endpoint, Instant success, Instant retryUntil, Instant now) {
            Map<String, Instant> deadlines = new HashMap<>(retryAfter);
            deadlines.values().removeIf(deadline -> !deadline.isAfter(now));
            if (retryUntil != null) {
                deadlines.put(endpoint, retryUntil);
            } else {
                deadlines.remove(endpoint);
            }
            return new State(installationId, success, deadlines);
        }
    }

    static final class Locked implements AutoCloseable {
        private final Path lockPath;
        private final FileLock lock;
        private final Path statePath;

        private Locked(Path lockPath, FileLock lock, Path statePath) {
            this.lockPath = lockPath;
            this.lock = lock;
            this.statePath = statePath;
        }

        State read() throws IOException {
            Properties properties = new Properties();
            try (InputStream input = Files.newInputStream(statePath)) {
                properties.load(input);
            } catch (NoSuchFileException ex) {
                return null;
            } catch (IllegalArgumentException ex) {
                throw new IOException("Invalid state format", ex);
            }

            if (!VERSION.equals(properties.getProperty("version"))) {
                throw new IOException("Unsupported state version");
            }
            String storedId = properties.getProperty("installation_id");
            if (storedId == null) {
                throw new IOException("Missing installation ID");
            }

            try {
                UUID id = UUID.fromString(storedId);
                if (id.version() != 4 || id.variant() != 2 || !id.toString().equalsIgnoreCase(storedId)) {
                    throw new IOException("Invalid installation ID");
                }
                String storedSuccess = properties.getProperty("last_success");
                Instant lastSuccess = storedSuccess == null ? null : Instant.parse(storedSuccess);
                Map<String, Instant> retryAfter = new HashMap<>();
                for (String name : properties.stringPropertyNames()) {
                    if (name.startsWith(RETRY_PREFIX)) {
                        retryAfter.put(name.substring(RETRY_PREFIX.length()),
                                Instant.parse(properties.getProperty(name)));
                    }
                }
                return new State(id, lastSuccess, retryAfter);
            } catch (IllegalArgumentException | DateTimeException ex) {
                throw new IOException("Invalid state format", ex);
            }
        }

        void write(State state) throws IOException {
            Properties properties = new Properties();
            properties.setProperty("version", VERSION);
            properties.setProperty("installation_id", state.installationId().toString());
            if (state.lastSuccess() != null) {
                properties.setProperty("last_success", state.lastSuccess().toString());
            }
            state.retryAfter().forEach((endpoint, deadline) ->
                    properties.setProperty(RETRY_PREFIX + endpoint, deadline.toString()));

            Path temporary = Files.createTempFile(statePath.getParent(), "telemetrika-", ".tmp");
            try {
                try (OutputStream output = Files.newOutputStream(temporary)) {
                    properties.store(output, "Telemetrika installation state");
                }
                Files.move(temporary, statePath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }

        @Override
        public void close() throws IOException {
            try {
                lock.channel().close();
            } finally {
                HELD_IN_JVM.remove(lockPath);
            }
        }
    }
}
