package com.fintech.qa.csa.core;

import org.bson.Document;

import java.util.List;
import java.util.Map;

/**
 * Dot-notation access into nested BSON documents. Numeric segments index into arrays ("legs.0.amount").
 */
public final class FieldPaths {

    private FieldPaths() {
    }

    public static Object get(Document doc, String path) {
        if (doc == null || path == null || path.isBlank()) {
            return null;
        }
        Object current = doc;
        for (String segment : path.split("\\.")) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(segment);
            } else if (current instanceof List<?> list) {
                int idx;
                try {
                    idx = Integer.parseInt(segment);
                } catch (NumberFormatException e) {
                    return null;
                }
                current = idx >= 0 && idx < list.size() ? list.get(idx) : null;
            } else {
                return null;
            }
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    public static String asString(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.util.Date d) {
            return d.toInstant().toString(); // ISO-8601 UTC, independent of the server locale / zone
        }
        return value.toString();
    }

    public static boolean isBlank(Object value) {
        return value == null || value.toString().isBlank();
    }
}
