package com.fintech.qa.csa.modules.scheme;

import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.execution.ExecutionContext;
import com.fintech.qa.csa.execution.ExecutionContext.RecordRef;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import com.fintech.qa.csa.execution.ValidationModule;
import org.bson.Document;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Module 2 – Mastercard and Visa specification-based validation. Mastercard and Visa rules are kept separate;
 * a record is only validated against the rules of the scheme whose category it belongs to.
 */
@Component
public class SchemeSpecModule implements ValidationModule {

    @Override
    public List<ModuleName> names() {
        return List.of(ModuleName.SCHEME_SPEC);
    }

    @Override
    public ModuleRun run(ModuleName name, ExecutionContext ctx) {
        ModuleRun run = new ModuleRun(ModuleName.SCHEME_SPEC);
        SpecCatalog catalog = SpecCatalog.load(ctx.config().scheme.specsDirectory);
        catalog.issues().forEach(i -> run.notes.add("Spec load issue " + i.file() + " / " + i.ruleId() + ": " + i.problem()));
        for (String scheme : List.of("MASTERCARD", "VISA")) {
            if (catalog.forScheme(scheme).isEmpty()) {
                run.block("No " + scheme + " specification rules loaded (" + (scheme.equals("VISA") ? "DEP-04" : "DEP-03") + ")");
            }
        }
        if (ctx.config().scheme.categoriesByScheme.isEmpty()) {
            run.block("scheme.categoriesByScheme is not configured – scheme records cannot be located");
        }
        if (catalog.rules().isEmpty() || !ctx.requireSource(run)) {
            run.metrics.put("rulesLoaded", catalog.rules().size());
            return run.finish();
        }

        SpecEngine engine = new SpecEngine();
        Map<String, Object> perCategory = new LinkedHashMap<>();
        ctx.config().scheme.categoriesByScheme.forEach((scheme, categories) -> {
            List<SpecRule> schemeRules = catalog.forScheme(scheme);
            for (String category : categories) {
                CategoryMapping m = ctx.requireCategory(category, run);
                if (m == null) continue;
                Document filter = ctx.businessDateFilter(m);
                if (filter == null) {
                    run.block("Category " + category + " has no businessDateField");
                    continue;
                }
                List<SpecRule> applicable = schemeRules.stream()
                        .filter(r -> r.recordCategory == null || r.recordCategory.equals(category)).toList();
                long before = run.fetched;
                long expected = ctx.gateway().count(m.collection, filter);
                run.fetched += ctx.gateway().streamById(m.collection, filter, m.idField, d -> {
                    RecordView v = new RecordView(d, m);
                    List<RuleResult> results = new ArrayList<>();
                    for (SpecRule r : applicable) {
                        results.add(engine.apply(r, v));
                    }
                    run.recordOutcome(results);
                    for (int i = 0; i < results.size(); i++) {
                        RuleResult r = results.get(i);
                        if (r.outcome().isDefect()) {
                            SpecRule rule = applicable.get(i);
                            ctx.raise(ModuleName.SCHEME_SPEC, r, RecordRef.of(m, d), ExecutionContext.evidence(
                                    "scheme", scheme, "messageType", v.str("messageType"), "field", rule.field,
                                    "value", v.str(rule.field)), rule.source == null ? null : rule.source.toString());
                            run.exceptionsRaised++;
                        }
                    }
                });
                if (expected != run.fetched - before) {
                    run.block(category + ": counted " + expected + " but fetched " + (run.fetched - before));
                }
                perCategory.put(category, Map.of("scheme", scheme, "records", run.fetched - before, "rules", applicable.size()));
            }
        });
        run.metrics.put("rulesLoaded", catalog.rules().size());
        run.metrics.put("categories", perCategory);
        return run.finish();
    }
}
