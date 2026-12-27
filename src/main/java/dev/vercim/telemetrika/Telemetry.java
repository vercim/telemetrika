package dev.vercim.telemetrika;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** An asynchronous snapshot client for one project and state directory. */
public final class Telemetry implements AutoCloseable {
    private final Delivery delivery;

    private Telemetry(Settings settings, Clock clock, Worker worker, Transport transport) {
        delivery = new Delivery(settings, clock, worker, transport);
    }

    /** The project ID and state directory together identify one installation. */
    public static Builder builder(String projectId) {
        return new Builder(projectId);
    }

    /** Schedules the first check and returns. Repeated calls on an open client have no effect. */
    public void start() {
        delivery.start();
    }

    /** Stops future work without waiting for a request already handed to the transport. */
    @Override
    public void close() {
        delivery.close();
    }

    /** Registers the receiver, delivery policy and fields before the client starts. */
    public static final class Builder {
        private final String projectId;
        private final Fields.Registration fields = new Fields.Registration();
        private URI endpoint;
        private Path stateDirectory;
        private Duration interval = Duration.ofDays(7);
        private BooleanSupplier enabled = () -> true;
        private Executor collectionExecutor;

        private Builder(String projectId) {
            this.projectId = projectId;
        }

        /** Sets the absolute HTTPS URL for JSON POSTs. Redirects are never followed. */
        public Builder endpoint(URI endpoint) {
            this.endpoint = endpoint;
            return this;
        }

        /** Stores the installation ID and delivery times under a telemetrika subdirectory. */
        public Builder stateDirectory(Path stateDirectory) {
            this.stateDirectory = stateDirectory;
            return this;
        }

        /** Sets the positive delay after a successful response. Defaults to seven days. */
        public Builder interval(Duration interval) {
            this.interval = interval;
            return this;
        }

        /** Defaults to enabled. Both the worker and the collection executor may check this flag. */
        public Builder enabled(BooleanSupplier enabled) {
            this.enabled = Objects.requireNonNull(enabled, "enabled");
            return this;
        }

        /** Runs field predicates and suppliers on this executor. By default they run on the worker. */
        public Builder collectionExecutor(Executor collectionExecutor) {
            this.collectionExecutor = Objects.requireNonNull(collectionExecutor, "collectionExecutor");
            return this;
        }

        /** Reads a string, boolean or finite primitive number per attempt. Failed reads become JSON null. */
        public Builder field(String name, Supplier<?> value) {
            return field(name, value, () -> true);
        }

        /** Omits the key without reading the value if the predicate returns false or throws an exception. */
        public Builder field(String name, Supplier<?> value, BooleanSupplier enabled) {
            fields.add(name, value, enabled);
            return this;
        }

        /** Configures a nested JSON object once. Empty groups are omitted from each snapshot. */
        public Builder group(String name, Consumer<GroupBuilder> configure) {
            GroupBuilder.register(fields, name, configure);
            return this;
        }

        /** Validates the settings and freezes registrations. Call {@link Telemetry#start()} to begin. */
        public Telemetry build() {
            return new Telemetry(settings(), Clock.systemUTC(), new Worker.Scheduled(), new HttpTransport());
        }

        Telemetry build(Clock clock, Worker worker, Transport transport) {
            return new Telemetry(settings(), clock, worker, transport);
        }

        private Settings settings() {
            if (projectId == null || projectId.isBlank()
                    || !StandardCharsets.UTF_8.newEncoder().canEncode(projectId)) {
                throw new IllegalArgumentException("A non-blank project ID is required");
            }
            if (!isHttpsEndpoint(endpoint)) {
                throw new IllegalArgumentException("An absolute HTTPS endpoint is required");
            }
            if (stateDirectory == null) {
                throw new IllegalArgumentException("A state directory is required");
            }
            if (interval == null || interval.isZero() || interval.isNegative()) {
                throw new IllegalArgumentException("The sending interval must be positive");
            }
            return new Settings(projectId, endpoint, stateDirectory, interval, enabled,
                    collectionExecutor, fields.freeze());
        }

        private static boolean isHttpsEndpoint(URI endpoint) {
            if (endpoint == null || !"https".equalsIgnoreCase(endpoint.getScheme())
                    || endpoint.getHost() == null || endpoint.getRawUserInfo() != null
                    || endpoint.getRawFragment() != null
                    || !StandardCharsets.UTF_8.newEncoder().canEncode(endpoint.toString())) {
                return false;
            }
            int port = endpoint.getPort();
            return port == -1 || (port > 0 && port <= 65535);
        }
    }

    /** Registers the fields and child groups of one group. */
    public static final class GroupBuilder {
        private final Fields.Registration fields = new Fields.Registration();

        private GroupBuilder() {
        }

        /** Registers a field in this group with the same rules as {@link Builder#field(String, Supplier)}. */
        public GroupBuilder field(String name, Supplier<?> value) {
            return field(name, value, () -> true);
        }

        /** Reads and includes the field only when its predicate returns true. */
        public GroupBuilder field(String name, Supplier<?> value, BooleanSupplier enabled) {
            fields.add(name, value, enabled);
            return this;
        }

        /** Registers a child group. Names must be unique among siblings. */
        public GroupBuilder group(String name, Consumer<GroupBuilder> configure) {
            register(fields, name, configure);
            return this;
        }

        private static void register(Fields.Registration parent, String name, Consumer<GroupBuilder> configure) {
            GroupBuilder group = new GroupBuilder();
            configure.accept(group);
            parent.group(name, group.fields.freeze());
        }
    }

    record Settings(String projectId, URI endpoint, Path stateDirectory, Duration interval,
                    BooleanSupplier enabled, Executor collectionExecutor, Fields fields) {
    }
}
