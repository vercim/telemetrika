package im.verc.telemetrika;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class WireContractTest {
    @Test
    void serializesTheHandyCamFixtureAcceptedByTheWorker() throws Exception {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("minecraft_version", "26.3");
        fields.put("loader", "fabric");
        fields.put("mod_version", "2.1.0-beta");
        var installation = UUID.fromString("701c5de9-0753-4cb5-a26a-32817bbcb017");

        try (var fixture = getClass().getResourceAsStream("/fixtures/handycam-v1.json")) {
            assertNotNull(fixture);
            String expected = new String(fixture.readAllBytes(), StandardCharsets.UTF_8).strip();
            assertEquals(expected, SnapshotJson.encode("handycam", installation, fields));
        }
    }
}
