package dev.vercim.telemetrika;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotTest {
    @TempDir
    Path stateDirectory;

    private final TestClock clock = new TestClock();
    private final TestWorker worker = new TestWorker(clock);
    private final RecordingTransport transport = new RecordingTransport();

    @Test
    void reportsScalarValuesAndOmitsDisabledKeysAndEmptyGroups() {
        try (Telemetry telemetry = builder()
                .field("mode", () -> "строка \"quoted\"\\\n\t\u0001 🚀")
                .field("byte", () -> (byte) 0)
                .field("short", () -> (short) -7)
                .field("int", () -> 12)
                .field("long", () -> Long.MAX_VALUE)
                .field("float", () -> 1.5f)
                .field("double", () -> -0.25d)
                .field("absent", SnapshotTest::unexpectedRead, () -> false)
                .field("bad_predicate", SnapshotTest::unexpectedRead, SnapshotTest::unavailable)
                .field("nan", () -> Double.NaN)
                .field("infinity", () -> Float.POSITIVE_INFINITY)
                .field("object", () -> List.of(1))
                .group("features", group -> group
                        .field("a", () -> true)
                        .field("b", () -> false)
                        .field("c", SnapshotTest::unavailable)
                        .field("d", SnapshotTest::unexpectedRead, () -> false))
                .group("empty", group -> group.group("nested", child ->
                        child.field("skip", SnapshotTest::unexpectedRead, () -> false)))
                .build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
        }

        assertEquals(1, transport.posts.size());
        var post = transport.posts.get(0);
        assertEquals(4, post.installationId().version());
        assertEquals(2, post.installationId().variant());
        assertEquals("""
                {"project_id":"test","installation_id":"%s","fields":{"mode":"строка \\"quoted\\"\\\\\\n\\t\\u0001 \\ud83d\\ude80","byte":0,"short":-7,"int":12,"long":9223372036854775807,"float":1.5,"double":-0.25,"nan":null,"infinity":null,"object":null,"features":{"a":true,"b":false,"c":null}}}
                """.strip().formatted(post.installationId()), post.json());
    }

    @Test
    void sendsAReportEvenWhenAllItsFieldsAreNull() {
        try (Telemetry telemetry = builder()
                .field("absent_value", () -> null)
                .group("features", group -> group.field("unavailable", SnapshotTest::unavailable))
                .build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
        }

        assertEquals(1, transport.posts.size());
        assertTrue(transport.posts.get(0).json()
                .endsWith("\"fields\":{\"absent_value\":null,\"features\":{\"unavailable\":null}}}"));
    }

    @Test
    void checksEmptySnapshotsAgainWithoutCreatingAnInstallationId() throws IOException {
        var available = new AtomicBoolean();
        try (Telemetry telemetry = builder().field("value", () -> 0, available::get)
                .build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
            assertTrue(transport.posts.isEmpty());
            try (StateStore.Locked locked = new StateStore(stateDirectory, "test").tryOpen()) {
                assertNull(locked.read());
            }
            available.set(true);
            worker.advance(Duration.ofMinutes(1));
        }
        assertEquals(1, transport.posts.size());
        assertTrue(transport.posts.get(0).json().endsWith("\"fields\":{\"value\":0}}"));
    }

    @Test
    void buildFreezesRegistrationWithoutReadingValuesOrCreatingFiles() {
        Path unused = stateDirectory.resolve("unused");
        var escapedGroup = new AtomicReference<Telemetry.GroupBuilder>();
        var source = new AtomicReference<>("on build");
        var reads = new AtomicInteger();
        var builder = builder().stateDirectory(unused)
                .field("mode", () -> {
                    reads.incrementAndGet();
                    return source.get();
                })
                .group("features", group -> {
                    escapedGroup.set(group);
                    group.field("known", () -> true);
                });

        try (Telemetry telemetry = builder.build(clock, worker, transport)) {
            assertFalse(Files.exists(unused));
            assertTrue(transport.posts.isEmpty());
            assertEquals(0, reads.get());
            source.set("on send");
            builder.field("added_later", SnapshotTest::unexpectedRead);
            escapedGroup.get().field("added_later", SnapshotTest::unexpectedRead);
            telemetry.start();
            worker.runReady();
        }

        assertTrue(transport.posts.get(0).json().endsWith("\"fields\":{\"mode\":\"on send\",\"features\":{\"known\":true}}}"));
    }

    @Test
    void rejectsDuplicateFieldsAndGroupsAtTheSameLevel() {
        assertThrows(IllegalArgumentException.class,
                () -> builder().field("x", () -> 1).field("x", () -> 2));
        assertThrows(IllegalArgumentException.class,
                () -> builder().field("x", () -> 1).group("x", group -> {}));
        assertThrows(IllegalArgumentException.class,
                () -> builder().group("x", group -> {}).field("x", () -> 1));
        assertThrows(IllegalArgumentException.class,
                () -> builder().group("x", group -> group.field("y", () -> true).field("y", () -> false)));
        assertThrows(IllegalArgumentException.class,
                () -> builder().group("x", group -> group.field("y", () -> true).group("y", child -> {})));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://example.com", "https:/no-host", "/relative", "https://host:65536",
            "https://user@host", "https://host/path#fragment"})
    void requiresAUsableHttpsEndpoint(String endpoint) {
        assertThrows(IllegalArgumentException.class, () -> builder().endpoint(URI.create(endpoint)).build());
    }

    @Test
    void rejectsMalformedUnicodeInEndpoint() {
        URI endpoint = URI.create("https://example.test/" + '\ud800');
        assertThrows(IllegalArgumentException.class, () -> builder().endpoint(endpoint).build());
    }

    @Test
    void validatesRequiredSettingsAndPositiveIntervals() {
        assertThrows(IllegalArgumentException.class, () -> Telemetry.builder(" ").build());
        assertThrows(IllegalArgumentException.class, () -> builder().endpoint(null).build());
        assertThrows(IllegalArgumentException.class, () -> builder().stateDirectory(null).build());
        assertThrows(IllegalArgumentException.class, () -> builder().interval(Duration.ZERO).build());
        assertThrows(IllegalArgumentException.class, () -> builder().interval(Duration.ofSeconds(-1)).build());
    }

    private Telemetry.Builder builder() {
        return Telemetry.builder("test").endpoint(URI.create("https://example.test/v1/snapshots"))
                .stateDirectory(stateDirectory);
    }

    private static <T> T unavailable() {
        throw new IllegalStateException("unavailable");
    }

    private static Object unexpectedRead() {
        throw new AssertionError("An excluded source was called");
    }
}
