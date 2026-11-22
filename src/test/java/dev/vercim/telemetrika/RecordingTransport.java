package dev.vercim.telemetrika;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

final class RecordingTransport implements Transport {
    private static final Pattern INSTALLATION_ID = Pattern.compile("\"installation_id\":\"([0-9a-f-]+)\"");

    private final Transport delegate;
    final List<Post> posts = new CopyOnWriteArrayList<>();

    RecordingTransport() {
        this((endpoint, json) -> new Response(204, null));
    }

    RecordingTransport(Transport delegate) {
        this.delegate = delegate;
    }

    @Override
    public Response post(URI endpoint, String json) throws IOException, InterruptedException {
        posts.add(new Post(endpoint, json));
        return delegate.post(endpoint, json);
    }

    record Post(URI endpoint, String json) {
        UUID installationId() {
            var match = INSTALLATION_ID.matcher(json);
            assertTrue(match.find(), json);
            return UUID.fromString(match.group(1));
        }
    }
}
