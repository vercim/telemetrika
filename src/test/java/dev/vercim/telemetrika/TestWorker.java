package dev.vercim.telemetrika;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertNull;

final class TestWorker implements Worker {
    private final TestClock clock;
    private Runnable scheduled;
    private Instant wakeUp;
    private boolean stopped;

    TestWorker(TestClock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized void schedule(Runnable task, Duration delay) {
        if (stopped) {
            throw new AssertionError("Scheduled a task after shutdown");
        }
        assertNull(scheduled, "Only one wake-up may be queued");
        scheduled = task;
        wakeUp = clock.instant().plus(delay);
    }

    @Override
    public synchronized void stop() {
        stopped = true;
        scheduled = null;
        wakeUp = null;
    }

    synchronized Instant wakeUp() {
        return wakeUp;
    }

    void runReady() {
        Runnable task;
        synchronized (this) {
            if (wakeUp == null || clock.instant().isBefore(wakeUp)) {
                return;
            }
            task = scheduled;
            scheduled = null;
            wakeUp = null;
        }
        task.run();
    }

    void advance(Duration elapsed) {
        clock.advance(elapsed);
        runReady();
    }
}
