package im.verc.telemetrika;

import javax.net.ssl.SSLContext;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Runs the public client and a loopback HTTPS receiver in a standalone demo JVM. */
public final class LocalDemo {
    private static final String PROJECT = "local-demo";

    private LocalDemo() {
    }

    public static void main(String[] args) throws Exception {
        Path stateDirectory = Path.of("build/demo-state").toAbsolutePath();
        BlockingQueue<Received> received = new LinkedBlockingQueue<>();
        var mode = new AtomicReference<>("before");
        try (LoopbackReceiver receiver = new LoopbackReceiver(exchange -> {
            try (exchange) {
                var request = LoopbackReceiver.Request.read(exchange);
                Instant arrival = Instant.now();
                exchange.sendResponseHeaders(204, -1);
                received.add(new Received(arrival, request));
            }
        })) {
            SSLContext.setDefault(receiver.tls());
            System.out.println("Local HTTPS receiver " + receiver.endpoint());
            System.out.println("Demo state " + stateDirectory.resolve("telemetrika"));
            try (Telemetry telemetry = Telemetry.builder(PROJECT)
                    .endpoint(receiver.endpoint())
                    .stateDirectory(stateDirectory)
                    .interval(Duration.ofSeconds(3))
                    .field("mode", mode::get)
                    .field("count", () -> 0)
                    .group("features", features -> features
                            .field("off", () -> false)
                            .field("unavailable", () -> null)
                            .field("hidden", () -> true, () -> false))
                    .build()) {
                telemetry.start();
                printNext(received);
                mode.set("after");
                Instant lastArrival = printNext(received);
                waitForSuccess(stateDirectory, lastArrival);
            }
        }
    }

    private static Instant printNext(BlockingQueue<Received> received) throws InterruptedException {
        Received report = received.poll(15, TimeUnit.SECONDS);
        if (report == null) {
            throw new IllegalStateException("No snapshot reached the local HTTPS receiver");
        }
        System.out.println(report.time() + " " + report.request().method() + " " + report.request().path());
        System.out.println(report.request().body());
        return report.time();
    }

    private static void waitForSuccess(Path directory, Instant arrival) throws Exception {
        var store = new StateStore(directory, PROJECT);
        for (int poll = 0; poll < 250; poll++) {
            try (StateStore.Locked locked = store.tryOpen()) {
                if (locked != null) {
                    Instant saved = locked.read().lastSuccess();
                    if (saved != null && !saved.isBefore(arrival)) {
                        System.out.println("Last success recorded " + saved);
                        return;
                    }
                }
            }
            TimeUnit.MILLISECONDS.sleep(20);
        }
        throw new IllegalStateException("The client did not record the last successful response");
    }

    private record Received(Instant time, LoopbackReceiver.Request request) {
    }
}
