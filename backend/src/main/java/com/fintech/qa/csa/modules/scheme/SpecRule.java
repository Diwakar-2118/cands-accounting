package com.fintech.qa.csa.modules.scheme;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * One rule extracted from an official scheme specification. Every rule must reference its source document,
 * section and page. Rules with status NEEDS_CLARIFICATION are reported but never pass or fail.
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public class SpecRule {

    public enum Check { PRESENCE, CONDITIONAL_PRESENCE, LENGTH_FIXED, LENGTH_MAX, LENGTH_RANGE, FORMAT_REGEX, VALID_VALUES, NUMERIC, CURRENCY_ISO }

    public enum Status { CONFIRMED, NEEDS_CLARIFICATION }

    public static class Source {
        public String document;
        public String version;
        public String section;
        public String page;

        @Override
        public String toString() {
            return document + (version == null ? "" : " v" + version) + " §" + section + " p." + page;
        }
    }

    public String id;
    /** MASTERCARD or VISA. */
    public String scheme;
    /** Logical category the rule applies to (e.g. MC_CLEARING); null = all categories of the scheme. */
    public String recordCategory;
    /** Message / record types the rule applies to (matched against logical field messageType); empty = all. */
    public List<String> messageTypes = new ArrayList<>();
    /** Logical field (as mapped in the category) – e.g. a data element alias defined in the mapping. */
    public String field;
    public Check check;
    public Integer length;
    public Integer minLength;
    public Integer maxLength;
    public String regex;
    public List<String> values = new ArrayList<>();
    public String conditionField;
    public List<String> conditionValues = new ArrayList<>();
    public String severity = "HIGH";
    public Status status = Status.CONFIRMED;
    public String description;
    public Source source;

    /** Returns null when the rule definition is complete, otherwise what is missing. */
    public String definitionProblem() {
        if (id == null || scheme == null || field == null || check == null) return "id, scheme, field and check are mandatory";
        if (source == null || blank(source.document) || blank(source.section) || blank(source.page))
            return "source document, section and page are mandatory";
        return switch (check) {
            case LENGTH_FIXED -> length == null ? "length required" : null;
            case LENGTH_MAX -> maxLength == null ? "maxLength required" : null;
            case LENGTH_RANGE -> minLength == null || maxLength == null ? "minLength and maxLength required" : null;
            case FORMAT_REGEX -> blank(regex) ? "regex required" : null;
            case VALID_VALUES -> values.isEmpty() ? "values required" : null;
            case CONDITIONAL_PRESENCE -> blank(conditionField) || conditionValues.isEmpty() ? "conditionField and conditionValues required" : null;
            default -> null;
        };
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
