package dev.vercim.telemetrika;

import java.util.Map;
import java.util.UUID;

/** Encodes the closed set of values produced by Fields. */
final class SnapshotJson {
    private SnapshotJson() {
    }

    static String encode(String projectId, UUID installationId, Map<String, Object> fields) {
        StringBuilder json = new StringBuilder("{\"project_id\":");
        string(json, projectId);
        json.append(",\"installation_id\":");
        string(json, installationId.toString());
        json.append(",\"fields\":");
        object(json, fields);
        return json.append('}').toString();
    }

    private static void object(StringBuilder json, Map<?, ?> fields) {
        json.append('{');
        boolean first = true;
        for (var field : fields.entrySet()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            string(json, (String) field.getKey());
            json.append(':');
            Object value = field.getValue();
            if (value instanceof String str) {
                string(json, str);
            } else if (value instanceof Map<?, ?> group) {
                object(json, group);
            } else {
                json.append(value);
            }
        }
        json.append('}');
    }

    private static void string(StringBuilder json, String value) {
        json.append('"');
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            switch (ch) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\b' -> json.append("\\b");
                case '\f' -> json.append("\\f");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (ch < 0x20 || Character.isSurrogate(ch)) {
                        json.append("\\u");
                        for (int shift = 12; shift >= 0; shift -= 4) {
                            json.append(Character.forDigit((ch >> shift) & 0xf, 16));
                        }
                    } else {
                        json.append(ch);
                    }
                }
            }
        }
        json.append('"');
    }
}
