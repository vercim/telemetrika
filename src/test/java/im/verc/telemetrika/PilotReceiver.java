package im.verc.telemetrika;

import java.util.concurrent.CountDownLatch;

public final class PilotReceiver {
    private PilotReceiver() {
    }

    public static void main(String[] args) throws Exception {
        try (var receiver = new LoopbackReceiver(exchange -> {
            try (exchange) {
                var request = LoopbackReceiver.Request.read(exchange);
                if (!request.path().getPath().equals("/v1/snapshots")) {
                    exchange.sendResponseHeaders(404, -1);
                } else if (!request.method().equals("POST")) {
                    exchange.sendResponseHeaders(405, -1);
                } else {
                    System.out.println(request.body());
                    exchange.sendResponseHeaders(204, -1);
                }
            }
        })) {
            System.out.println("Local HTTPS receiver " + receiver.endpoint());
            System.out.println("Press Ctrl+C to stop the receiver.");
            new CountDownLatch(1).await();
        }
    }
}
