package com.fintech.qa.csa.core;

import org.bson.types.Decimal128;

import java.math.BigDecimal;

/**
 * Reads monetary values exactly. Never performs floating point arithmetic.
 */
public final class MoneyReader {

    private MoneyReader() {
    }

    /**
     * @param raw        the raw BSON value (may be null)
     * @param minorUnits when integers are stored as minor units (e.g. paise), the number of decimal places; 0 otherwise
     * @return null if raw is null, otherwise a MoneyValue (value null when not parseable)
     */
    public static MoneyValue read(Object raw, int minorUnits) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Decimal128 d) {
            if (d.isNaN() || d.isInfinite()) {
                return new MoneyValue(null, "decimal", false);
            }
            return new MoneyValue(d.bigDecimalValue(), "decimal", false);
        }
        if (raw instanceof BigDecimal b) {
            return new MoneyValue(b, "decimal", false);
        }
        if (raw instanceof Integer i) {
            return new MoneyValue(BigDecimal.valueOf(i.longValue(), minorUnits), "int", false);
        }
        if (raw instanceof Long l) {
            return new MoneyValue(BigDecimal.valueOf(l, minorUnits), "long", false);
        }
        if (raw instanceof String s) {
            String t = s.trim();
            if (t.isEmpty()) {
                return new MoneyValue(null, "string", false);
            }
            try {
                return new MoneyValue(new BigDecimal(t), "string", false);
            } catch (NumberFormatException e) {
                return new MoneyValue(null, "string", false);
            }
        }
        if (raw instanceof Double || raw instanceof Float) {
            double d = ((Number) raw).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return new MoneyValue(null, "double", true);
            }
            // Shortest decimal representation of the stored binary value; flagged as a defect by callers.
            return new MoneyValue(new BigDecimal(Double.toString(d)), "double", true);
        }
        return new MoneyValue(null, raw.getClass().getSimpleName(), false);
    }

    public static String format(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }
}
