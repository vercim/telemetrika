package dev.vercim.telemetrika;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class WireContractTest {
    @Test
    void serializesTheSharedSnapshotFixture() throws Exception {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("minecraft_version", "1.0");
        fields.put("loader", "fabric");
        fields.put("mod_version", "1.0.0");
        var installation = UUID.fromString("701c5de9-0753-4cb5-a26a-32817bbcb017");

        try (var fixture = getClass().getResourceAsStream("/test.json")) {
            assertNotNull(fixture, "The snapshot fixture must be on the test classpath.");
            String expected = new String(fixture.readAllBytes(), StandardCharsets.UTF_8).strip();
            assertEquals(expected, SnapshotJson.encode("test", installation, fields));
        }
    }
}
