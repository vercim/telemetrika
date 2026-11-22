package dev.vercim.telemetrika;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(20)
class StateLockTest {
    @TempDir
    Path stateDirectory;

    @Test
    void anotherJvmHoldingTheLockBlocksCollectionUntilItReleasesIt() throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        if (!Files.isRegularFile(java)) {
            java = java.resolveSibling("java.exe");
        }
        String classpath = classLocation(FileLockProcess.class) + File.pathSeparator + classLocation(Telemetry.class);
        Process holder = new ProcessBuilder(java.toString(), "-cp", classpath, FileLockProcess.class.getName(),
                stateDirectory.toString()).redirectErrorStream(true).start();

        try {
            var clock = new TestClock();
            var worker = new TestWorker(clock);
            var transport = new RecordingTransport();
            var reads = new AtomicInteger();
            try (Telemetry telemetry = Telemetry.builder("locked")
                    .endpoint(URI.create("https://example.test/snapshots"))
                    .stateDirectory(stateDirectory)
                    .field("value", reads::incrementAndGet)
                    .build(clock, worker, transport)) {
                var ready = CompletableFuture.supplyAsync(() -> {
                    try (var output = holder.inputReader(StandardCharsets.UTF_8)) {
                        return output.readLine();
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                });
                assertEquals("locked", ready.get(5, TimeUnit.SECONDS));

                telemetry.start();
                worker.runReady();
                assertEquals(0, reads.get());
                assertTrue(transport.posts.isEmpty());

                holder.getOutputStream().close();
                assertTrue(holder.waitFor(5, TimeUnit.SECONDS), "The child must release its lock and exit");
                assertEquals(0, holder.exitValue());

                worker.advance(Duration.ofMinutes(1));
                assertEquals(1, reads.get());
                assertEquals(1, transport.posts.size());
            }
        } finally {
            if (holder.isAlive()) {
                holder.destroyForcibly();
                holder.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static Path classLocation(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }
}

final class FileLockProcess {
    public static void main(String[] args) throws IOException {
        try (var locked = new StateStore(Path.of(args[0]), "locked").tryOpen()) {
            if (locked == null) {
                throw new IllegalStateException("Could not take the file lock");
            }
            System.out.println("locked");
            System.in.read();
        }
    }
}
