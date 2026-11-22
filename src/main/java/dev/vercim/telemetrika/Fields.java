package dev.vercim.telemetrika;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Field registration and snapshot collection, independent of the transport. */
final class Fields {
    private static final Object OMIT = new Object();
    private final Map<String, Entry> entries;

    private Fields(Map<String, Entry> entries) {
        this.entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
    }

    Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        entries.forEach((name, entry) -> {
            Object value = entry.read();
            if (value != OMIT) {
                result.put(name, value);
            }
        });
        return Collections.unmodifiableMap(result);
    }

    private static Object collect(Supplier<?> source, BooleanSupplier enabled) {
        try {
            if (!enabled.getAsBoolean()) {
                return OMIT;
            }
        } catch (Exception ex) {
            return OMIT;
        }

        try {
            Object value = source.get();
            if (value instanceof String || value instanceof Boolean || value instanceof Byte
                    || value instanceof Short || value instanceof Integer || value instanceof Long
                    || value instanceof Float f && Float.isFinite(f)
                    || value instanceof Double d && Double.isFinite(d)) {
                return value;
            }
        } catch (Exception ex) {
            return null;
        }
        return null;
    }

    static final class Registration {
        private final Map<String, Entry> entries = new LinkedHashMap<>();

        void add(String name, Supplier<?> value, BooleanSupplier enabled) {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(enabled, "enabled");
            put(name, () -> collect(value, enabled));
        }

        void group(String name, Fields children) {
            put(name, () -> {
                Map<String, Object> result = children.snapshot();
                return result.isEmpty() ? OMIT : result;
            });
        }

        private void put(String name, Entry entry) {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("Empty field name");
            }
            if (entries.putIfAbsent(name, entry) != null) {
                throw new IllegalArgumentException("Duplicate field: " + name);
            }
        }

        Fields freeze() {
            return new Fields(entries);
        }
    }

    private interface Entry {
        Object read();
    }
}
