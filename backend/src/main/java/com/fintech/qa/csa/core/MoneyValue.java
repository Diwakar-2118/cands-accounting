package com.fintech.qa.csa.core;

import java.math.BigDecimal;

/**
 * An exactly-parsed monetary value read from BSON.
 *
 * @param value      exact value, or null when not parseable
 * @param sourceType BSON/Java type it was read from
 * @param floating   true when the stored value was a binary floating point number (a data-type defect)
 */
public record MoneyValue(BigDecimal value, String sourceType, boolean floating) {
    public boolean parseable() {
        return value != null;
    }
}
