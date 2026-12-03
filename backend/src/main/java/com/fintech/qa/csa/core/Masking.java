package com.fintech.qa.csa.core;

import org.bson.Document;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks cardholder data and strips sensitive authentication data before anything is stored or returned as evidence.
 */
public final class Masking {

    /** Keys (case-insensitive, normalised without separators) that are never copied into evidence. */
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "cvv", "cvv2", "cvc", "cvc2", "cid", "pin", "pinblock", "track", "track1", "track2", "trackdata",
            "password", "secret", "otp");

    private static final Pattern PAN_LIKE = Pattern.compile("(?<!\\d)(\\d{6})(\\d{3,9})(\\d{4})(?!\\d)");

    private Masking() {
    }

    /** Masks any 13–19 digit run as first6 + * + last4. */
    public static String maskPan(String value) {
        if (value == null) {
            return null;
        }
        Matcher m = PAN_LIKE.matcher(value);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, m.group(1) + "*".repeat(m.group(2).length()) + m.group(3));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static boolean isSensitiveKey(String key) {
        String k = key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return SENSITIVE_KEYS.contains(k);
    }

    /** Deep copy of a document with sensitive keys removed and PAN-like strings masked. */
    public static Document sanitize(Document source) {
        if (source == null) {
            return null;
        }
        Document out = new Document();
        for (Map.Entry<String, Object> e : source.entrySet()) {
            if (isSensitiveKey(e.getKey())) {
                continue;
            }
            out.put(e.getKey(), sanitizeValue(e.getValue()));
        }
        return out;
    }

    private static Object sanitizeValue(Object v) {
        if (v instanceof Document d) {
            return sanitize(d);
        }
        if (v instanceof Map<?, ?> map) {
            Document d = new Document();
            map.forEach((k, val) -> d.put(String.valueOf(k), val));
            return sanitize(d);
        }
        if (v instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            list.forEach(item -> out.add(sanitizeValue(item)));
            return out;
        }
        if (v instanceof String s) {
            return maskPan(s);
        }
        return v;
    }
}
