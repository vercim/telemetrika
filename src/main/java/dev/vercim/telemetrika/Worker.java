package dev.vercim.telemetrika;

import java.time.Duration;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Runs tasks in sequence, off the caller's thread, with no periodic jobs. */
interface Worker {
    void schedule(Runnable task, Duration delay);

    void stop();

    final class Scheduled implements Worker {
        private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "telemetrika-worker");
            thread.setDaemon(true);
            return thread;
        });

        Scheduled() {
            executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        }

        @Override
        public void schedule(Runnable task, Duration delay) {
            long nanos;
            try {
                nanos = delay.toNanos();
            } catch (ArithmeticException ex) {
                nanos = Long.MAX_VALUE;
            }
            executor.schedule(task, nanos, TimeUnit.NANOSECONDS);
        }

        @Override
        public void stop() {
            executor.shutdown();
        }
    }
}
