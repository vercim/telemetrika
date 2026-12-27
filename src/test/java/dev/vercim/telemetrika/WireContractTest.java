package dev.vercim.telemetrika;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class WireContractTest {
    @Test
    void sendsTheSharedSnapshotFixture(@TempDir Path stateDirectory) throws Exception {
        var installation = UUID.fromString("701c5de9-0753-4cb5-a26a-32817bbcb017");
        try (var state = new StateStore(stateDirectory, "test").tryOpen()) {
            assertNotNull(state);
            state.write(new StateStore.State(installation, null, Map.of()));
        }

        var clock = new TestClock();
        var worker = new TestWorker(clock);
        var transport = new RecordingTransport();
        try (var telemetry = Telemetry.builder("test")
                .endpoint(URI.create("https://example.test/v1/snapshots"))
                .stateDirectory(stateDirectory)
                .field("minecraft_version", () -> "1.0")
                .field("loader", () -> "fabric")
                .field("mod_version", () -> "1.0.0")
                .field("config_version", () -> 5)
                .group("settings", settings -> settings.field("master_intensity", () -> 1.6f))
                .group("experimental_features", features -> features
                        .group("walk_bob", walkBob -> walkBob
                                .field("enabled", () -> true)
                                .field("intensity", () -> 2.5f)
                                .field("frequency", () -> 0.9f)
                                .field("vertical_multiplier", () -> 2.0f)
                                .field("sprint_multiplier", () -> 2.2f))
                        .group("bow_draw_tilt", drawTilt -> drawTilt.field("enabled", () -> false))
                        .group("bow_crosshair_shrink", crosshairShrink -> crosshairShrink
                                .field("enabled", () -> false)
                                .field("amount", () -> 0.75f)))
                .build(clock, worker, transport)) {
            telemetry.start();
            worker.runReady();
        }

        assertEquals(1, transport.posts.size());
        try (var fixture = getClass().getResourceAsStream("/test.json")) {
            assertNotNull(fixture, "The snapshot fixture must be on the test classpath.");
            String expected = new String(fixture.readAllBytes(), StandardCharsets.UTF_8).strip();
            assertEquals(expected, transport.posts.get(0).json());
        }
    }
}
