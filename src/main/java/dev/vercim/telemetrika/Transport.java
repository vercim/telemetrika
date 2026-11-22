package dev.vercim.telemetrika;

import java.io.IOException;
import java.net.URI;

interface Transport {
    Response post(URI endpoint, String json) throws IOException, InterruptedException;

    record Response(int status, String retryAfter) {
    }
}
