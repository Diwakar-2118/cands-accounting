package com.fintech.qa.csa.modules.recon;

import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfig.OutgoingFileDataConfig;
import com.fintech.qa.csa.core.MoneyReader;
import com.fintech.qa.csa.core.MoneyValue;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.core.Severity;
import com.fintech.qa.csa.execution.ExecutionContext;
import com.fintech.qa.csa.execution.ExecutionContext.RecordRef;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import org.bson.Document;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Control totals of outgoing scheme files: the records stored for each outgoing file must add up to the file's own
 * metadata (record count, and control amount when stored). Record-level content (every eligible clearing record
 * present exactly once with the right amount) is checked by the OUTGOING_FILE_DATA reconciliation pairs.
 */
final class OutgoingFileControl {

    private OutgoingFileControl() {
    }

    static Map<String, Object> check(ExecutionContext ctx, ModuleRun run) {
        OutgoingFileDataConfig cfg = ctx.config().outgoingFileData;
        Map<String, Object> out = new LinkedHashMap<>();
        if (cfg == null || cfg.recordCategory == null || cfg.fileCategory == null) {
            run.record(RuleResult.notConfigured("OFD-RECORD-COUNT", "outgoingFileData.recordCategory / fileCategory"));
            out.put("status", "NOT_CONFIGURED (DEP-16)");
            return out;
        }
        CategoryMapping rm = ctx.requireCategory(cfg.recordCategory, run);
        CategoryMapping fm = ctx.requireCategory(cfg.fileCategory, run);
        if (rm == null || fm == null) return out;
        var rd = ctx.businessDate().plusDays(cfg.recordDayOffset);
        var fd = ctx.businessDate().plusDays(cfg.fileDayOffset);
        Document rf = ctx.businessDateFilter(rm, rd, rd);
        Document ff = ctx.businessDateFilter(fm, fd, fd);
        if (rf == null || ff == null) {
            run.block("Outgoing file data categories need a businessDateField");
            return out;
        }
        Map<String, long[]> counts = new TreeMap<>();
        Map<String, BigDecimal> amounts = new TreeMap<>();
        List<String> invalidAmounts = new ArrayList<>();
        ctx.gateway().streamById(rm.collection, rf, rm.idField, d -> {
            RecordView r = new RecordView(d, rm);
            String file = r.str(cfg.recordFileField);
            if (file == null) file = "(no file)";
            counts.computeIfAbsent(file, k -> new long[1])[0]++;
            MoneyValue v = r.money(cfg.recordAmountField);
            if (v != null && v.parseable()) amounts.merge(file, v.value(), BigDecimal::add);
            else if (invalidAmounts.size() < 20) invalidAmounts.add(r.documentId());
        });
        List<Map<String, Object>> rows = new ArrayList<>();
        java.util.Set<String> seenFiles = new java.util.HashSet<>();
        ctx.gateway().streamById(fm.collection, ff, fm.idField, d -> {
            RecordView f = new RecordView(d, fm);
            String name = f.str(cfg.fileNameField);
            if (name == null) return;
            seenFiles.add(name);
            if (cfg.fileNamePattern != null && !name.matches(cfg.fileNamePattern)) return;
            long actual = counts.getOrDefault(name, new long[1])[0];
            BigDecimal sum = amounts.getOrDefault(name, BigDecimal.ZERO);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("fileName", name);
            row.put("recordsInData", actual);
            row.put("amountInData", MoneyReader.format(sum));
            List<String> issues = new ArrayList<>();
            Long declared = cfg.fileRecordCountField == null ? null : asLong(f.raw(cfg.fileRecordCountField));
            row.put("declaredRecordCount", declared);
            if (declared == null) {
                run.record(RuleResult.notApplicable("OFD-RECORD-COUNT", "file has no record count"));
            } else {
                RuleResult r = declared == actual ? RuleResult.pass("OFD-RECORD-COUNT")
                        : RuleResult.fail("OFD-RECORD-COUNT", Severity.CRITICAL, cfg.fileRecordCountField, String.valueOf(declared),
                        String.valueOf(actual), "Outgoing file " + name + " declares " + declared + " records but " + actual
                                + " records were written");
                record(ctx, run, fm, f, r, issues);
            }
            if (cfg.fileAmountField != null) {
                MoneyValue declaredAmt = f.money(cfg.fileAmountField);
                row.put("declaredAmount", declaredAmt == null || !declaredAmt.parseable() ? null : MoneyReader.format(declaredAmt.value()));
                RuleResult r = declaredAmt == null || !declaredAmt.parseable()
                        ? RuleResult.fail("OFD-AMOUNT-TOTAL", Severity.HIGH, cfg.fileAmountField, "control amount", "missing",
                        "Outgoing file " + name + " has no control amount")
                        : declaredAmt.value().compareTo(sum) == 0 ? RuleResult.pass("OFD-AMOUNT-TOTAL")
                        : RuleResult.fail("OFD-AMOUNT-TOTAL", Severity.CRITICAL, cfg.fileAmountField,
                        MoneyReader.format(declaredAmt.value()), MoneyReader.format(sum),
                        "Outgoing file " + name + " control amount differs from the sum of its records");
                record(ctx, run, fm, f, r, issues);
            }
            row.put("issues", issues);
            rows.add(row);
        });
        // records pointing at a file that has no metadata for the day
        counts.forEach((file, c) -> {
            if (!seenFiles.contains(file)) {
                RuleResult r = RuleResult.fail("OFD-UNKNOWN-FILE", Severity.HIGH, cfg.recordFileField, "known outgoing file", file,
                        c[0] + " outgoing record(s) reference file " + file + " which has no file metadata");
                run.record(r);
                ctx.raise(ModuleName.OUTGOING_FILE_DATA, r, new RecordRef(rm.collection, null, null, null, null, null, null, null),
                        ExecutionContext.evidence("fileName", file, "records", c[0]), null);
                run.exceptionsRaised++;
            }
        });
        if (!invalidAmounts.isEmpty()) {
            run.notes.add("Records without a parseable amount (excluded from control totals): " + invalidAmounts);
        }
        out.put("files", rows);
        return out;
    }

    private static void record(ExecutionContext ctx, ModuleRun run, CategoryMapping fm, RecordView f, RuleResult r, List<String> issues) {
        run.record(r);
        if (r.outcome().isDefect()) {
            issues.add(r.ruleId() + ": " + r.message());
            ctx.raise(ModuleName.OUTGOING_FILE_DATA, r, new RecordRef(fm.collection, f.documentId(), null, null, null, null, null, null),
                    ExecutionContext.evidence("fileName", f.str("fileName"), "fileStatus", f.str("fileStatus")), null);
            run.exceptionsRaised++;
        }
    }

    private static Long asLong(Object raw) {
        if (raw instanceof Number n) return n.longValue();
        if (raw instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
