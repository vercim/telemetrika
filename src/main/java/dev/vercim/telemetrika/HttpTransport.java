package dev.vercim.telemetrika;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

final class HttpTransport implements Transport {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final Duration requestTimeout;
    private HttpClient client;

    HttpTransport() {
        this(REQUEST_TIMEOUT);
    }

    HttpTransport(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    @Override
    public Response post(URI endpoint, String json) throws IOException, InterruptedException {
        if (client == null) {
            client = HttpClient.newBuilder()
                    .connectTimeout(CONNECT_TIMEOUT)
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
        }
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        // Only the status and Retry-After matter. An unfinished body must not delay delivery.
        try {
            response.body().close();
        } catch (IOException ignored) {
            // The response status has already been received.
        }
        return new Response(response.statusCode(), response.headers().firstValue("Retry-After").orElse(null));
    }
}
