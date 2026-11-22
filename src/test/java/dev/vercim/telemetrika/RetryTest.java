package dev.vercim.telemetrika;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetryTest {
    private static final String PROJECT = "retry-test";
    private static final URI ENDPOINT = URI.create("https://example.test/v1/snapshots");
    private static final Duration NORMAL_INTERVAL = Duration.ofHours(8);
    private static final Duration FIRST_PAUSE = Duration.ofMinutes(5);
    private static final Duration SECOND_PAUSE = Duration.ofMinutes(30);

    @TempDir
    Path stateDirectory;

    private final TestClock clock = new TestClock();

    @Test
    void threeFailuresSuspendTheRunAndRestartCollectsAFreshReport() {
        var enabled = new AtomicBoolean(true);
        var value = new AtomicInteger();
        var failures = new AtomicInteger();
        var transport = new RecordingTransport((endpoint, json) -> {
            if (failures.getAndIncrement() < 3) {
                throw new IOException("simulated failure");
            }
            return new Transport.Response(204, null);
        });
        var worker = new TestWorker(clock);
        var builder = builder().enabled(enabled::get).field("mode", value::get);

        try (Telemetry telemetry = builder.build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
            assertEquals(1, transport.posts.size());
            assertEquals(clock.instant().plus(FIRST_PAUSE), worker.wakeUp());

            enabled.set(false);
            worker.advance(FIRST_PAUSE);
            assertEquals(1, transport.posts.size());
            enabled.set(true);
            value.set(1);
            worker.advance(Duration.ofMinutes(1));
            assertEquals(2, transport.posts.size());
            assertEquals(clock.instant().plus(SECOND_PAUSE), worker.wakeUp());

            value.set(2);
            worker.advance(SECOND_PAUSE);
            assertEquals(3, transport.posts.size());
            assertNull(worker.wakeUp());
            telemetry.start();
            worker.advance(Duration.ofDays(4));
            assertEquals(3, transport.posts.size());
        }

        value.set(3);
        var nextRun = new TestWorker(clock);
        try (Telemetry telemetry = builder.build(clock, nextRun, transport)) {
            telemetry.start();
            nextRun.runReady();
            assertEquals(clock.instant().plus(NORMAL_INTERVAL), nextRun.wakeUp());
        }

        assertEquals(4, transport.posts.size());
        var id = transport.posts.get(0).installationId();
        for (int index = 0; index < 4; index++) {
            var post = transport.posts.get(index);
            assertEquals(id, post.installationId());
            assertTrue(post.json().contains("\"mode\":" + index));
        }
    }

    @Test
    void successResetsTheRetryBudgetAndTheOrdinaryIntervalStartsAtAcceptance() {
        var number = new AtomicInteger();
        var transport = new RecordingTransport((endpoint, json) -> {
            if (number.incrementAndGet() == 2) {
                clock.advance(Duration.ofSeconds(23));
                return new Transport.Response(201, null);
            }
            return new Transport.Response(502, null);
        });
        var worker = new TestWorker(clock);
        try (Telemetry telemetry = builder().build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
            worker.advance(FIRST_PAUSE);
            assertEquals(2, transport.posts.size());
            assertEquals(clock.instant().plus(NORMAL_INTERVAL), worker.wakeUp());
            worker.advance(NORMAL_INTERVAL);
            assertEquals(3, transport.posts.size());
            assertEquals(clock.instant().plus(FIRST_PAUSE), worker.wakeUp());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 400, 401, 403, 404, 422})
    void permanentResponsesLeaveTheRunStopped(int status) throws IOException {
        var transport = new RecordingTransport((endpoint, json) -> new Transport.Response(status, null));
        var worker = new TestWorker(clock);
        try (Telemetry telemetry = builder().build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
            assertNull(worker.wakeUp());
            worker.advance(Duration.ofDays(8));
        }
        assertEquals(1, transport.posts.size());
        try (StateStore.Locked locked = new StateStore(stateDirectory, PROJECT).tryOpen()) {
            assertNull(locked.read().lastSuccess());
        }
    }

    @Test
    void retryAfterSurvivesRestartOnlyForTheEndpointThatReturnedIt() {
        URI otherEndpoint = URI.create("https://example.test/v2/snapshots");
        var counter = new AtomicInteger();
        var transport = new RecordingTransport((endpoint, json) -> {
            if (counter.getAndIncrement() == 0) {
                return new Transport.Response(429, "3600");
            }
            return new Transport.Response(204, null);
        });
        Instant deadline = clock.instant().plus(Duration.ofHours(1));
        var builder = builder().interval(Duration.ofMinutes(10));
        var original = new TestWorker(clock);
        try (Telemetry telemetry = builder.build(clock, original, transport)) {
            telemetry.start();
            original.runReady();
            assertEquals(deadline, original.wakeUp());
        }
        var changedEndpoint = new TestWorker(clock);
        try (Telemetry telemetry = builder.endpoint(otherEndpoint).build(clock, changedEndpoint, transport)) {
            telemetry.start();
            changedEndpoint.runReady();
            assertEquals(otherEndpoint, transport.posts.get(1).endpoint());
        }

        URI sameEndpoint = URI.create("https://EXAMPLE.test:443/v1/snapshots");
        var restarted = new TestWorker(clock);
        try (Telemetry telemetry = builder.endpoint(sameEndpoint).build(clock, restarted, transport)) {
            telemetry.start();
            restarted.runReady();
            assertEquals(deadline, restarted.wakeUp());
            restarted.advance(Duration.ofHours(1).minusNanos(1));
            assertEquals(2, transport.posts.size());
            restarted.advance(Duration.ofNanos(1));
            assertEquals(3, transport.posts.size());
            assertEquals(sameEndpoint, transport.posts.get(2).endpoint());
            assertEquals(transport.posts.get(0).installationId(), transport.posts.get(2).installationId());
        }
    }

    @Test
    void persistsRetryAfterEvenWhenAThirdResponseExhaustsTheBudget() {
        var attempts = new AtomicInteger();
        var transport = new RecordingTransport((endpoint, json) -> switch (attempts.incrementAndGet()) {
            case 1 -> new Transport.Response(408, null);
            case 2 -> new Transport.Response(503, null);
            case 3 -> new Transport.Response(429, "Thu, 01 Jan 2026 02:00:00 GMT");
            default -> new Transport.Response(204, null);
        });

        var worker = new TestWorker(clock);
        try (Telemetry telemetry = builder().build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
            worker.advance(FIRST_PAUSE);
            worker.advance(SECOND_PAUSE);
            assertEquals(3, transport.posts.size());
            assertNull(worker.wakeUp());
        }

        var restarted = new TestWorker(clock);
        try (Telemetry telemetry = builder().build(clock, restarted, transport)) {
            telemetry.start();
            restarted.runReady();
            assertEquals(Instant.parse("2026-01-01T02:00:00Z"), restarted.wakeUp());
            assertEquals(3, transport.posts.size());
            restarted.advance(Duration.ofMinutes(85));
            assertEquals(4, transport.posts.size());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"3", "-20", "invalid date", "Mon, 30 Feb 2026 00:00:00 GMT"})
    void anInvalidOrShortRetryAfterCannotShortenTheBackoff(String header) {
        var transport = new RecordingTransport((endpoint, json) -> new Transport.Response(429, header));
        var worker = new TestWorker(clock);
        try (Telemetry telemetry = builder().build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
            assertEquals(clock.instant().plus(FIRST_PAUSE), worker.wakeUp());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"Thu, 01 Jan 2026 02:00:00 GMT", "Thursday, 01-Jan-26 02:00:00 GMT",
            "Thu Jan  1 02:00:00 2026"})
    void acceptsAllStandardHttpDateFormats(String date) {
        assertEquals(Instant.parse("2026-01-01T02:00:00Z"), RetryAfter.parse(date, clock.instant()));
    }

    private Telemetry.Builder builder() {
        return Telemetry.builder(PROJECT).endpoint(ENDPOINT).stateDirectory(stateDirectory).interval(NORMAL_INTERVAL)
                .field("available", () -> true);
    }
}
