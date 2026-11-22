package dev.vercim.telemetrika;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class LoopbackReceiver implements AutoCloseable {
    private final SSLContext tls;
    private final HttpsServer server;
    private final ExecutorService handlers = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "telemetrika-test-receiver");
        thread.setDaemon(true);
        return thread;
    });

    LoopbackReceiver(HttpHandler handler) throws IOException, GeneralSecurityException {
        tls = testTls();
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.setExecutor(handlers);
        server.createContext("/", handler);
        server.start();
    }

    URI endpoint() {
        return URI.create("https://127.0.0.1:" + server.getAddress().getPort() + "/v1/snapshots");
    }

    SSLContext tls() {
        return tls;
    }

    @Override
    public void close() {
        server.stop(0);
        handlers.shutdownNow();
    }

    private static SSLContext testTls() throws IOException, GeneralSecurityException {
        // The bundled key and certificate only exist on the test classpath.
        char[] password = "loopback".toCharArray();
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream input = LoopbackReceiver.class.getResourceAsStream("/loopback.p12")) {
            if (input == null) {
                throw new IOException("Missing loopback TLS fixture");
            }
            store.load(input, password);
        }
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, password);
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
        return context;
    }

    record Request(String method, URI path, String contentType, String body) {
        static Request read(HttpExchange exchange) throws IOException {
            try (InputStream input = exchange.getRequestBody()) {
                return new Request(exchange.getRequestMethod(), exchange.getRequestURI(),
                        exchange.getRequestHeaders().getFirst("Content-Type"),
                        new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }
}
