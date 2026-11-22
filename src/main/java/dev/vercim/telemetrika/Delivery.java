package dev.vercim.telemetrika;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger.Level;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.regex.Pattern;

final class Delivery {
    private static final System.Logger LOG = System.getLogger(Telemetry.class.getPackageName());
    private static final Duration RECHECK = Duration.ofMinutes(1);
    private static final Duration FIRST_RETRY = Duration.ofMinutes(5);
    private static final Duration SECOND_RETRY = Duration.ofMinutes(30);
    private static final int MAX_ATTEMPTS = 3;
    private static final Pattern URI_ESCAPE = Pattern.compile("%[0-9a-fA-F]{2}");

    private final Telemetry.Settings settings;
    private final StateStore store;
    private final String endpointKey;
    private final Clock clock;
    private final Worker worker;

    private final Object lifecycle = new Object();
    private volatile boolean closed;
    private boolean started;
    private Transport transport;
    private FutureTask<Map<String, Object>> pendingCollection;

    // Only the worker reads and updates delivery state.
    private Instant lastSuccessInRun;
    private Instant retryAfterInRun;
    private Instant nextRetry;
    private int failedAttempts;

    Delivery(Telemetry.Settings settings, Clock clock, Worker worker, Transport transport) {
        this.settings = settings;
        this.clock = clock;
        this.worker = worker;
        this.transport = transport;
        store = new StateStore(settings.stateDirectory(), settings.projectId());
        endpointKey = endpointKey(settings.endpoint());
    }

    void start() {
        synchronized (lifecycle) {
            if (closed) {
                throw new IllegalStateException("Telemetry is closed");
            }
            if (!started) {
                worker.schedule(this::check, Duration.ZERO);
                started = true;
            }
        }
    }

    void close() {
        synchronized (lifecycle) {
            if (closed) {
                return;
            }
            closed = true;
            transport = null;
            if (pendingCollection != null) {
                pendingCollection.cancel(false);
            }
            worker.stop();
        }
    }

    private void check() {
        if (closed) {
            return;
        }
        Instant next = enabled() ? checkState() : recheckAt();
        if (next != null) {
            Duration delay = Duration.between(clock.instant(), next);
            synchronized (lifecycle) {
                if (!closed) {
                    worker.schedule(this::check, delay.isNegative() ? Duration.ZERO : delay);
                }
            }
        }
    }

    private Instant checkState() {
        if (closed) {
            return null;
        }
        try {
            StateStore.Locked locked = store.tryOpen();
            if (locked == null) {
                LOG.log(Level.DEBUG, "STATE_BUSY");
                return recheckAt();
            }
            try {
                return checkLocked(locked);
            } finally {
                try {
                    locked.close();
                } catch (IOException ex) {
                    LOG.log(Level.WARNING, "STATE_UNLOCK_FAILED");
                }
            }
        } catch (IOException | SecurityException ex) {
            LOG.log(Level.WARNING, "STATE_UNAVAILABLE");
            return recheckAt();
        }
    }

    private Instant checkLocked(StateStore.Locked locked) throws IOException {
        StateStore.State state = locked.read();
        Instant lastSuccess = lastSuccessInRun;
        Instant retryAfter = retryAfterInRun;
        if (state != null) {
            lastSuccess = later(lastSuccess, state.lastSuccess());
            retryAfter = later(retryAfter, state.retryAfter().get(endpointKey));
        }
        Instant regularDue = lastSuccess == null ? null : plus(lastSuccess, settings.interval());
        Instant due = later(regularDue, later(nextRetry, retryAfter));
        if (due != null && clock.instant().isBefore(due)) {
            return due;
        }

        Map<String, Object> fields = collect();
        if (closed) {
            return null;
        }
        if (fields == null || fields.isEmpty()) {
            return recheckAt();
        }
        if (state == null) {
            state = StateStore.State.create();
            if (!write(locked, state)) {
                return recheckAt();
            }
        }
        String json = SnapshotJson.encode(settings.projectId(), state.installationId(), fields);
        Transport activeTransport;
        synchronized (lifecycle) {
            if (closed) {
                return null;
            }
            activeTransport = transport;
        }
        return post(activeTransport, locked, state, json);
    }

    private Map<String, Object> collect() {
        FutureTask<Map<String, Object>> task = new FutureTask<>(
                () -> closed || !enabled() ? null : settings.fields().snapshot());
        synchronized (lifecycle) {
            if (closed) {
                return null;
            }
            pendingCollection = task;
        }

        try {
            if (settings.collectionExecutor() == null) {
                task.run();
            } else {
                settings.collectionExecutor().execute(task);
            }
            return task.get();
        } catch (CancellationException ex) {
            return null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof Error error) {
                throw error;
            }
            LOG.log(Level.WARNING, "COLLECTION_FAILED");
            return null;
        } catch (RuntimeException ex) {
            LOG.log(Level.WARNING, "COLLECTION_REJECTED");
            return null;
        } finally {
            task.cancel(false);
            synchronized (lifecycle) {
                pendingCollection = null;
            }
        }
    }

    private Instant post(Transport activeTransport, StateStore.Locked locked, StateStore.State state, String json) {
        Transport.Response response;
        try {
            response = activeTransport.post(settings.endpoint(), json);
        } catch (HttpTimeoutException ex) {
            LOG.log(Level.WARNING, "HTTP_TIMEOUT");
            return retry(clock.instant());
        } catch (IOException | UncheckedIOException ex) {
            LOG.log(Level.WARNING, "HTTP_IO_FAILED");
            return retry(clock.instant());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            LOG.log(Level.WARNING, "HTTP_INTERRUPTED");
            return retry(clock.instant());
        }

        Instant now = clock.instant();
        int status = response.status();
        if (status >= 200 && status < 300) {
            LOG.log(Level.DEBUG, "HTTP_ACCEPTED status=" + status);
            failedAttempts = 0;
            nextRetry = null;
            retryAfterInRun = null;
            lastSuccessInRun = now;
            write(locked, state.afterAttempt(endpointKey, now, null, now));
            return plus(now, settings.interval());
        }
        if (status == 408 || status == 429 || (status >= 500 && status < 600)) {
            LOG.log(Level.WARNING, "HTTP_RETRYABLE status=" + status);
            if (status == 429) {
                Instant until = RetryAfter.parse(response.retryAfter(), now);
                if (until != null && until.isAfter(now)) {
                    retryAfterInRun = until;
                    write(locked, state.afterAttempt(endpointKey, state.lastSuccess(), until, now));
                }
            }
            return retry(now);
        }
        LOG.log(Level.WARNING, "HTTP_PERMANENT status=" + status);
        return null;
    }

    private Instant retry(Instant now) {
        failedAttempts++;
        if (failedAttempts >= MAX_ATTEMPTS) {
            LOG.log(Level.WARNING, "RETRIES_EXHAUSTED");
            return null;
        }
        Duration backoff = failedAttempts == 1 ? FIRST_RETRY : SECOND_RETRY;
        nextRetry = later(plus(now, backoff), retryAfterInRun);
        return nextRetry;
    }

    private boolean enabled() {
        try {
            return settings.enabled().getAsBoolean();
        } catch (Exception ex) {
            LOG.log(Level.WARNING, "ENABLED_CHECK_FAILED");
            return false;
        }
    }

    private static boolean write(StateStore.Locked locked, StateStore.State state) {
        try {
            locked.write(state);
            return true;
        } catch (IOException | SecurityException ex) {
            LOG.log(Level.WARNING, "STATE_WRITE_FAILED");
            return false;
        }
    }

    private Instant recheckAt() {
        return plus(clock.instant(), RECHECK);
    }

    private static Instant later(Instant first, Instant second) {
        if (first == null) {
            return second;
        }
        return second == null || first.isAfter(second) ? first : second;
    }

    private static Instant plus(Instant time, Duration duration) {
        try {
            return time.plus(duration);
        } catch (ArithmeticException | DateTimeException ex) {
            return Instant.MAX;
        }
    }

    private static String endpointKey(URI endpoint) {
        URI ascii = URI.create(endpoint.toASCIIString());
        String host = ascii.getHost().toLowerCase(Locale.ROOT);
        int port = ascii.getPort() == -1 ? 443 : ascii.getPort();
        String path = ascii.getRawPath().isEmpty() ? "/" : ascii.getRawPath();
        String query = ascii.getRawQuery();
        String target = query == null ? path : path + "?" + query;
        String canonical = URI_ESCAPE.matcher(target)
                .replaceAll(match -> match.group().toUpperCase(Locale.ROOT));
        return StateStore.key(host + ":" + port + canonical);
    }
}
