package dev.vercim.telemetrika;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(15)
class DeliveryTest {
    private static final String PROJECT = "example";
    private static final URI ENDPOINT = URI.create("https://example.test/v1/snapshots");
    private static final URI OTHER_ENDPOINT = URI.create("https://other.test/v1/snapshots");
    private static final Duration DEFAULT_INTERVAL = Duration.ofDays(7);
    private static final Duration MINUTE = Duration.ofMinutes(1);

    @TempDir
    Path stateDirectory;

    private final TestClock clock = new TestClock();
    private final RecordingTransport transport = new RecordingTransport();

    @Test
    void restartKeepsTheIdAndWaitsUntilTheExactDueTimeEvenAfterChangingEndpoint() throws IOException {
        Instant first = clock.instant();
        sendOnce(builder());
        var initialPost = transport.posts.get(0);
        assertEquals(first, readState().lastSuccess());

        clock.advance(Duration.ofDays(2));
        var mode = new AtomicReference<>("at startup");
        var reads = new AtomicInteger();
        var worker = new TestWorker(clock);
        try (Telemetry telemetry = builder().endpoint(OTHER_ENDPOINT)
                .field("mode", () -> {
                    reads.incrementAndGet();
                    return mode.get();
                })
                .build(clock, worker, transport)) {
            telemetry.start();
            telemetry.start();
            worker.runReady();
            assertEquals(first.plus(DEFAULT_INTERVAL), worker.wakeUp());
            assertEquals(0, reads.get());

            mode.set("at deadline");
            worker.advance(Duration.ofDays(5).minusNanos(1));
            assertEquals(1, transport.posts.size());
            assertEquals(0, reads.get());
            worker.advance(Duration.ofNanos(1));
            assertEquals(1, reads.get());
        }
        assertEquals(2, transport.posts.size());
        var moved = transport.posts.get(1);
        assertEquals(OTHER_ENDPOINT, moved.endpoint());
        assertEquals(initialPost.installationId(), moved.installationId());
        assertTrue(moved.json().contains("\"mode\":\"at deadline\""));
        assertEquals(clock.instant(), readState().lastSuccess());
    }

    @Test
    void longDowntimeResultsInOnlyOneFreshSnapshot() {
        sendOnce(builder());
        clock.advance(Duration.ofDays(40));

        var worker = new TestWorker(clock);
        try (Telemetry telemetry = builder().field("version", () -> 2).build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
            worker.runReady();
            assertEquals(clock.instant().plus(DEFAULT_INTERVAL), worker.wakeUp());
        }

        assertEquals(2, transport.posts.size());
        assertEquals(transport.posts.get(0).installationId(), transport.posts.get(1).installationId());
        assertTrue(transport.posts.get(1).json().contains("\"version\":2"));
    }

    @Test
    void projectAndDirectoryTogetherIdentifyAnInstallation() {
        sendOnce(builder());
        sendOnce(Telemetry.builder("other").endpoint(ENDPOINT).stateDirectory(stateDirectory).field("mode", () -> 1));
        sendOnce(builder().stateDirectory(stateDirectory.resolve("another-profile")));

        assertEquals(3, transport.posts.size());
        var ids = new HashSet<>();
        transport.posts.forEach(post -> ids.add(post.installationId()));
        assertEquals(3, ids.size());
    }

    @Test
    void disableAndPredicateFailureAvoidAllWorkUntilEnabledAgain() {
        var enabled = new AtomicBoolean();
        var shouldThrow = new AtomicBoolean(true);
        var reads = new AtomicInteger();
        var worker = new TestWorker(clock);
        try (Telemetry telemetry = builder()
                .enabled(() -> {
                    if (shouldThrow.get()) {
                        throw new IllegalArgumentException("private setting");
                    }
                    return enabled.get();
                })
                .field("feature", reads::incrementAndGet)
                .build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
            assertEquals(clock.instant().plus(MINUTE), worker.wakeUp());
            shouldThrow.set(false);
            worker.advance(MINUTE);
            assertFalse(Files.exists(stateDirectory.resolve("telemetrika")));
            assertEquals(0, reads.get());
            assertTrue(transport.posts.isEmpty());

            enabled.set(true);
            worker.advance(MINUTE);
            assertEquals(1, reads.get());
            assertEquals(1, transport.posts.size());
        }
    }

    @Test
    void closeCancelsAFutureDeadlineAndIsIdempotent() {
        sendOnce(builder());

        var worker = new TestWorker(clock);
        try (Telemetry telemetry = builder().field("must_not_read", () -> {
            throw new AssertionError("Read after closing");
        }).build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
            telemetry.close();
            telemetry.close();
            assertThrows(IllegalStateException.class, telemetry::start);
            worker.advance(DEFAULT_INTERVAL);
        }

        assertEquals(1, transport.posts.size());
    }

    @Test
    void closeCancelsQueuedCollectionAndReleasesTheAttemptForOtherClients() throws Exception {
        BlockingQueue<Runnable> collection = new LinkedBlockingQueue<>();
        var worker = new TestWorker(clock);
        try (Telemetry telemetry = builder().collectionExecutor(collection::add)
                .field("must_not_read", () -> {
                    throw new AssertionError("Ran a cancelled collection");
                })
                .build(clock, worker, transport)) {
            telemetry.start();
            CompletableFuture<Void> attempt = CompletableFuture.runAsync(worker::runReady);
            Runnable pending = collection.poll(5, TimeUnit.SECONDS);
            assertNotNull(pending, "Collection was not queued");

            var competingWorker = new TestWorker(clock);
            try (Telemetry competing = builder().build(clock, competingWorker, transport)) {
                competing.start();
                competingWorker.runReady();
                assertTrue(transport.posts.isEmpty(), "The first client holds the attempt lock");
                assertEquals(clock.instant().plus(MINUTE), competingWorker.wakeUp());

                telemetry.close();
                pending.run();
                attempt.get(5, TimeUnit.SECONDS);
                assertTrue(transport.posts.isEmpty());
                competingWorker.advance(MINUTE);
                assertEquals(1, transport.posts.size());
            }
        }
    }

    @Test
    void checksPermissionAgainAndReadsFieldsOnTheSuppliedExecutor() throws Exception {
        BlockingQueue<Runnable> collection = new LinkedBlockingQueue<>();
        var worker = new TestWorker(clock);
        var enabled = new AtomicBoolean(true);
        var readThread = new AtomicReference<Thread>();
        var transportThread = new AtomicReference<Thread>();
        var recording = new RecordingTransport((endpoint, json) -> {
            transportThread.set(Thread.currentThread());
            return new Transport.Response(204, null);
        });

        try (Telemetry telemetry = builder()
                .enabled(enabled::get)
                .collectionExecutor(collection::add)
                .field("where", () -> {
                    readThread.set(Thread.currentThread());
                    return true;
                })
                .build(clock, worker, recording)) {
            telemetry.start();
            var blocked = CompletableFuture.runAsync(worker::runReady);
            Runnable pending = collection.poll(5, TimeUnit.SECONDS);
            assertNotNull(pending);
            enabled.set(false);
            pending.run();
            blocked.get(5, TimeUnit.SECONDS);
            assertNull(readThread.get());
            assertTrue(recording.posts.isEmpty());

            enabled.set(true);
            clock.advance(MINUTE);
            var allowed = CompletableFuture.runAsync(worker::runReady);
            pending = collection.poll(5, TimeUnit.SECONDS);
            assertNotNull(pending);
            pending.run();
            allowed.get(5, TimeUnit.SECONDS);
            assertSame(Thread.currentThread(), readThread.get());
            assertNotNull(transportThread.get());
            assertFalse(readThread.get() == transportThread.get());
            assertEquals(1, recording.posts.size());
        }
    }

    @Test
    void closeReturnsWhileAnInFlightPostCanStillRecordItsSuccess() throws Exception {
        var sending = new CountDownLatch(1);
        var respond = new CountDownLatch(1);
        var blocking = new RecordingTransport((endpoint, json) -> {
            sending.countDown();
            assertTrue(respond.await(5, TimeUnit.SECONDS), "The test must release the transport");
            return new Transport.Response(204, null);
        });
        var worker = new TestWorker(clock);

        try (Telemetry telemetry = builder().build(clock, worker, blocking)) {
            telemetry.start();
            var attempt = CompletableFuture.runAsync(worker::runReady);
            assertTrue(sending.await(5, TimeUnit.SECONDS));
            try {
                telemetry.close();
                assertFalse(attempt.isDone());
            } finally {
                respond.countDown();
            }
            attempt.get(5, TimeUnit.SECONDS);
            assertEquals(clock.instant(), readState().lastSuccess());
            assertNull(worker.wakeUp());
        }
    }

    @Test
    void failedInitialWritePreventsARequestBeforeAnIdIsSaved() throws IOException {
        var worker = new TestWorker(clock);
        Path statePath = stateDirectory.resolve("telemetrika").resolve(StateStore.key(PROJECT) + ".properties");
        var obstruct = new AtomicBoolean(true);

        try (Telemetry telemetry = builder().field("value", () -> {
            if (obstruct.get()) {
                try {
                    Files.createDirectory(statePath);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }
            return 1;
        }).build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
            assertTrue(transport.posts.isEmpty());
            assertEquals(clock.instant().plus(MINUTE), worker.wakeUp());

            Files.delete(statePath);
            obstruct.set(false);
            worker.advance(MINUTE);
            assertEquals(1, transport.posts.size());
            assertEquals(transport.posts.get(0).installationId(), readState().installationId());
        }
    }

    @Test
    void failedSuccessWriteKeepsTheRegularIntervalForTheRunningClient() throws IOException {
        var worker = new TestWorker(clock);
        Path statePath = stateDirectory.resolve("telemetrika").resolve(StateStore.key(PROJECT) + ".properties");
        Path backup = stateDirectory.resolve("before-success.properties");
        var restore = new AtomicBoolean(true);
        var failedWrite = new RecordingTransport((endpoint, json) -> {
            if (restore.getAndSet(false)) {
                Files.move(statePath, backup);
                Files.createDirectory(statePath);
            }
            return new Transport.Response(204, null);
        });

        try (Telemetry telemetry = builder().build(clock, worker, failedWrite)) {
            telemetry.start();
            worker.runReady();
            Files.delete(statePath);
            Files.move(backup, statePath);

            assertNull(readState().lastSuccess());
            assertEquals(clock.instant().plus(DEFAULT_INTERVAL), worker.wakeUp());
            worker.advance(DEFAULT_INTERVAL.minusNanos(1));
            assertEquals(1, failedWrite.posts.size());
            worker.advance(Duration.ofNanos(1));
            assertEquals(2, failedWrite.posts.size());
            assertEquals(clock.instant(), readState().lastSuccess());
        }
    }

    private void sendOnce(Telemetry.Builder builder) {
        var worker = new TestWorker(clock);
        try (Telemetry telemetry = builder.build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
        }
    }

    private StateStore.State readState() throws IOException {
        try (StateStore.Locked locked = new StateStore(stateDirectory, PROJECT).tryOpen()) {
            return locked.read();
        }
    }

    private Telemetry.Builder builder() {
        return Telemetry.builder(PROJECT).endpoint(ENDPOINT).stateDirectory(stateDirectory)
                .field("present", () -> true);
    }
}
