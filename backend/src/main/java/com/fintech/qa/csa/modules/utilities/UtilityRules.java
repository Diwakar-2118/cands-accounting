package com.fintech.qa.csa.modules.utilities;

import com.fintech.qa.csa.config.PlatformConfig.BdfConfig;
import com.fintech.qa.csa.config.PlatformConfig.JournalVoucherConfig;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.core.Severity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Per-record rules for the C&S Utilities screens (Journal Voucher, UPI Summary BDF). Pure functions over a record
 * view and the configuration, so they are unit-testable without MongoDB. Logical field names used:
 * Journal voucher – jvName, fileName, scheme, jvStatus, fileFlag.  BDF – fileName, fileDate, processedAt, bdfGenerated.
 */
public final class UtilityRules {

    private UtilityRules() {
    }

    public static boolean jvTriggered(RecordView jv, JournalVoucherConfig cfg) {
        String name = jv.str("jvName");
        return name != null && !name.isBlank() && !cfg.notTriggeredJvNames.contains(name.trim());
    }

    public static List<RuleResult> journalVoucher(RecordView jv, JournalVoucherConfig cfg) {
        List<RuleResult> out = new ArrayList<>();
        String jvName = jv.str("jvName");
        String file = jv.str("fileName");
        boolean triggered = jvTriggered(jv, cfg);
        out.add(triggered ? RuleResult.pass("JV-TRIGGERED")
                : RuleResult.fail("JV-TRIGGERED", Severity.HIGH, "jvName", "journal voucher generated", String.valueOf(jvName),
                "Journal voucher not yet triggered for file " + file));

        String status = jv.str("jvStatus");
        if (cfg.completedStatuses.isEmpty()) {
            out.add(RuleResult.notConfigured("JV-STATUS", "journalVoucher.completedStatuses"));
        } else {
            out.add(status != null && cfg.completedStatuses.contains(status) ? RuleResult.pass("JV-STATUS")
                    : RuleResult.fail("JV-STATUS", Severity.HIGH, "jvStatus", "one of " + cfg.completedStatuses,
                    String.valueOf(status), "Journal voucher not completed for file " + file));
        }
        out.add(tokenRule("JV-FLAG", "fileFlag", jv.str("fileFlag"), cfg.flagNameTokens, jvName, triggered,
                "journalVoucher.flagNameTokens", "File flag"));
        out.add(tokenRule("JV-SCHEME", "scheme", jv.str("scheme"), cfg.schemeNameTokens, jvName, triggered,
                "journalVoucher.schemeNameTokens", "Scheme"));
        return out;
    }

    /** The JV name must contain the token configured for the value and no token configured for another value. */
    static RuleResult tokenRule(String id, String field, String value, Map<String, String> tokens, String jvName,
                                boolean triggered, String configKey, String label) {
        if (tokens.isEmpty()) return RuleResult.notConfigured(id, configKey);
        if (!triggered) return RuleResult.notApplicable(id, "journal voucher not triggered");
        String token = value == null ? null : tokens.get(value);
        if (token == null) {
            return RuleResult.fail(id, Severity.MEDIUM, field, "one of " + tokens.keySet(), String.valueOf(value),
                    label + " value has no configured JV-name token");
        }
        List<String> others = tokens.entrySet().stream().filter(e -> !e.getKey().equals(value)).map(Map.Entry::getValue)
                .filter(t -> !t.equals(token) && jvName.contains(t)).toList();
        if (!jvName.contains(token) || !others.isEmpty()) {
            return RuleResult.fail(id, Severity.HIGH, field, value + " (JV name containing " + token + ")", jvName,
                    label + " " + value + " does not match journal voucher " + jvName);
        }
        return RuleResult.pass(id);
    }

    public static boolean bdfGenerated(RecordView r, BdfConfig cfg) {
        Object v = r.raw("bdfGenerated");
        if (v instanceof Boolean b) return b;
        return v != null && cfg.generatedValues.contains(String.valueOf(v));
    }

    public static List<RuleResult> bdf(RecordView r, BdfConfig cfg, ZoneId zone) {
        List<RuleResult> out = new ArrayList<>();
        String fn = r.str("fileName");
        out.add(bdfGenerated(r, cfg) ? RuleResult.pass("BDF-GENERATED")
                : RuleResult.fail("BDF-GENERATED", Severity.HIGH, "bdfGenerated", "generated", String.valueOf(r.raw("bdfGenerated")),
                "BDF not generated for " + fn));

        LocalDate fileDate = toDate(r.raw("fileDate"), zone);
        if (cfg.fileNameDateRegex == null || cfg.fileNameDateFormats.isEmpty()) {
            out.add(RuleResult.notConfigured("BDF-FILE-DATE", "upiSummaryBdf.fileNameDateRegex / fileNameDateFormats"));
        } else if (fn == null || fileDate == null) {
            out.add(RuleResult.fail("BDF-FILE-DATE", Severity.MEDIUM, fn == null ? "fileName" : "fileDate", "present", "missing",
                    "File name or file date missing"));
        } else {
            Matcher m = Pattern.compile(cfg.fileNameDateRegex).matcher(fn);
            LocalDate inName = m.find() ? parse(m.group(1), cfg.fileNameDateFormats) : null;
            if (inName == null) {
                out.add(RuleResult.fail("BDF-FILE-DATE", Severity.MEDIUM, "fileName", "date matching " + cfg.fileNameDateFormats, fn,
                        "No parseable date in file name"));
            } else {
                out.add(inName.equals(fileDate) ? RuleResult.pass("BDF-FILE-DATE")
                        : RuleResult.fail("BDF-FILE-DATE", Severity.MEDIUM, "fileDate", inName + " (date in file name)",
                        fileDate.toString(), "File date differs from the date in the file name"));
            }
        }

        LocalDateTime processed = toDateTime(r.raw("processedAt"), zone);
        if (fileDate == null) {
            out.add(RuleResult.notApplicable("BDF-PROCESSED-ORDER", "no file date"));
        } else if (processed == null) {
            out.add(bdfGenerated(r, cfg)
                    ? RuleResult.fail("BDF-PROCESSED-ORDER", Severity.MEDIUM, "processedAt", "timestamp", "missing",
                    "BDF marked generated without a processed date/time")
                    : RuleResult.notApplicable("BDF-PROCESSED-ORDER", "not processed"));
        } else {
            out.add(processed.toLocalDate().isBefore(fileDate)
                    ? RuleResult.fail("BDF-PROCESSED-ORDER", Severity.MEDIUM, "processedAt", "on or after " + fileDate,
                    processed.toString(), "Processed before the file date")
                    : RuleResult.pass("BDF-PROCESSED-ORDER"));
        }
        return out;
    }

    static LocalDate parse(String text, List<String> formats) {
        for (String f : formats) {
            try {
                return LocalDate.parse(text, DateTimeFormatter.ofPattern(f, Locale.ENGLISH));
            } catch (RuntimeException ignored) {
                // try next
            }
        }
        return null;
    }

    static LocalDate toDate(Object raw, ZoneId zone) {
        if (raw instanceof Date d) return d.toInstant().atZone(zone).toLocalDate();
        if (raw instanceof String s && s.length() >= 10) {
            try {
                return LocalDate.parse(s.substring(0, 10));
            } catch (RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    static LocalDateTime toDateTime(Object raw, ZoneId zone) {
        if (raw instanceof Date d) return LocalDateTime.ofInstant(d.toInstant(), zone);
        if (raw instanceof String s) {
            try {
                return LocalDateTime.parse(s.trim().replace(' ', 'T'));
            } catch (RuntimeException e) {
                return null;
            }
        }
        return null;
    }
}
