package dev.vercim.telemetrika;

import javax.net.ssl.SSLContext;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ResourceLock("default-ssl-context")
@Timeout(15)
class HttpTransportTest {
    @TempDir
    Path stateDirectory;

    private final TestClock clock = new TestClock();
    private final TestWorker worker = new TestWorker(clock);
    private SSLContext previousTls;

    @BeforeEach
    void saveDefaultTls() throws Exception {
        previousTls = SSLContext.getDefault();
    }

    @AfterEach
    void restoreDefaultTls() {
        SSLContext.setDefault(previousTls);
    }

    @Test
    void snapshotDemo() throws Exception {
        var theme = new AtomicReference<>("light");
        var requests = new LinkedBlockingQueue<LoopbackReceiver.Request>();
        try (var receiver = new LoopbackReceiver(exchange -> {
            try (exchange) {
                requests.add(LoopbackReceiver.Request.read(exchange));
                exchange.sendResponseHeaders(204, -1);
            }
        })) {
            SSLContext.setDefault(receiver.tls());
            try (var telemetry = Telemetry.builder("test")
                    .endpoint(receiver.endpoint())
                    .stateDirectory(stateDirectory)
                    .field("theme", theme::get)
                    .build(clock, worker, new HttpTransport())) {
                telemetry.start();
                worker.runReady();
                var first = requests.remove();
                System.out.println("Day 0: " + first.method() + " " + first.path());
                System.out.println(first.body());

                worker.advance(Duration.ofDays(6));
                theme.set("dark");
                assertTrue(requests.isEmpty());
                System.out.println("Day 6: Theme changed. No snapshot due yet.");

                worker.advance(Duration.ofDays(1));
                var next = requests.remove();
                System.out.println("Day 7: " + next.method() + " " + next.path());
                System.out.println(next.body());
                try (var locked = new StateStore(stateDirectory, "test").tryOpen()) {
                    assertNotNull(locked);
                    var state = locked.read();
                    assertEquals(clock.instant(), state.lastSuccess());
                    String snapshot = """
                            {"project_id":"test","installation_id":"%s","fields":{"theme":"%s"}}
                            """.strip();
                    assertEquals(snapshot.formatted(state.installationId(), "light"), first.body());
                    assertEquals(snapshot.formatted(state.installationId(), "dark"), next.body());
                }
                assertTrue(requests.isEmpty());
                assertEquals(clock.instant().plus(Duration.ofDays(7)), worker.wakeUp());
            }
        }
    }

    @Test
    void startSendsUtf8JsonToALocalHttpsReceiverAndPersistsSuccess() throws Exception {
        BlockingQueue<LoopbackReceiver.Request> requests = new LinkedBlockingQueue<>();
        try (LoopbackReceiver receiver = new LoopbackReceiver(exchange -> {
            try (exchange) {
                requests.add(LoopbackReceiver.Request.read(exchange));
                exchange.sendResponseHeaders(202, -1);
            }
        })) {
            SSLContext.setDefault(receiver.tls());
            try (Telemetry telemetry = builder(receiver.endpoint())
                    .field("mode", () -> "включён")
                    .field("value", () -> 0)
                    .build(clock, worker, new HttpTransport())) {
                telemetry.start();
                worker.runReady();
            }
        }

        LoopbackReceiver.Request request = requests.poll();
        assertNotNull(request);
        assertTrue(requests.isEmpty());
        assertEquals("POST", request.method());
        assertEquals(URI.create("/v1/snapshots"), request.path());
        assertEquals("application/json", request.contentType());
        try (StateStore.Locked locked = new StateStore(stateDirectory, "test").tryOpen()) {
            StateStore.State state = locked.read();
            assertEquals(clock.instant(), state.lastSuccess());
            assertEquals(4, state.installationId().version());
            assertEquals("""
                    {"project_id":"test","installation_id":"%s","fields":{"mode":"включён","value":0}}
                    """.strip().formatted(state.installationId()), request.body());
        }
        // Check that the classes used at runtime came from the artifact, including on Java 17.
        var artifact = Path.of(Telemetry.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertTrue(Files.isRegularFile(artifact) && artifact.getFileName().toString().endsWith(".jar"),
                artifact::toString);
    }

    @Test
    void aRedirectIsNotFollowed() throws Exception {
        BlockingQueue<URI> paths = new LinkedBlockingQueue<>();
        try (LoopbackReceiver receiver = new LoopbackReceiver(exchange -> {
            try (exchange) {
                var request = LoopbackReceiver.Request.read(exchange);
                paths.add(request.path());
                if (request.path().getPath().equals("/redirected")) {
                    exchange.sendResponseHeaders(204, -1);
                } else {
                    exchange.getResponseHeaders().set("Location", "/redirected");
                    exchange.sendResponseHeaders(307, -1);
                }
            }
        })) {
            SSLContext.setDefault(receiver.tls());
            try (Telemetry telemetry = builder(receiver.endpoint()).field("demo", () -> true)
                    .build(clock, worker, new HttpTransport())) {
                telemetry.start();
                worker.runReady();
                assertNull(worker.wakeUp());
            }
        }

        assertEquals(List.of(URI.create("/v1/snapshots")), List.copyOf(paths));
    }

    @Test
    void realRetryAfterHeaderDelaysTheNextRequest() throws Exception {
        BlockingQueue<LoopbackReceiver.Request> requests = new LinkedBlockingQueue<>();
        try (LoopbackReceiver receiver = new LoopbackReceiver(exchange -> {
            try (exchange) {
                requests.add(LoopbackReceiver.Request.read(exchange));
                if (requests.size() == 1) {
                    exchange.getResponseHeaders().set("Retry-After", "1200");
                    exchange.sendResponseHeaders(429, -1);
                } else {
                    exchange.sendResponseHeaders(204, -1);
                }
            }
        })) {
            SSLContext.setDefault(receiver.tls());
            try (Telemetry telemetry = builder(receiver.endpoint()).field("demo", () -> true)
                    .build(clock, worker, new HttpTransport())) {
                telemetry.start();
                worker.runReady();
                assertEquals(1, requests.size());
                assertEquals(clock.instant().plus(Duration.ofMinutes(20)), worker.wakeUp());
                worker.advance(Duration.ofMinutes(5));
                assertEquals(1, requests.size());
                worker.advance(Duration.ofMinutes(15));
                assertEquals(2, requests.size());
            }
        }
    }

    @Test
    void aReceiverThatNeverSendsHeadersTimesOutAndGetsABackoff() throws Exception {
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (LoopbackReceiver receiver = new LoopbackReceiver(exchange -> {
            try (exchange) {
                LoopbackReceiver.Request.read(exchange);
                received.countDown();
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        })) {
            SSLContext.setDefault(receiver.tls());
            try (Telemetry telemetry = builder(receiver.endpoint()).field("demo", () -> true)
                    .build(clock, worker, new HttpTransport(Duration.ofSeconds(3)))) {
                telemetry.start();
                worker.runReady();
                assertTrue(received.await(1, TimeUnit.SECONDS), "The receiver must see the POST");
                assertEquals(clock.instant().plus(Duration.ofMinutes(5)), worker.wakeUp());
            } finally {
                release.countDown();
            }
        }

        try (StateStore.Locked locked = new StateStore(stateDirectory, "test").tryOpen()) {
            assertNull(locked.read().lastSuccess());
        }
    }

    private Telemetry.Builder builder(URI endpoint) {
        return Telemetry.builder("test").endpoint(endpoint).stateDirectory(stateDirectory);
    }
}
