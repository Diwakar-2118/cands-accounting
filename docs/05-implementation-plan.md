# Implementation Plan & Status

Status as verified on the synthetic demo dataset (embedded MongoDB, `demo` profile). **No module has been run against
the real C&S database yet**: that needs read-only access (DEP-01) and a confirmed mapping (DEP-02).

| Phase | Scope | Status |
|---|---|---|
| 1 | Analysis, dependency register, architecture, mapping template, rule catalogue | **Done**. Portal screenshots partly supplied (DEP-12 partial); scheme specs not supplied |
| 2 | Mastercard / Visa spec analysis → `config/specs/*.json` | **Blocked** on DEP-03/04. Spec engine + traceability model built; module reports INCOMPLETE |
| 3 | Data model, lifecycle, rules | **Done** (logical model; physical mapping blocked on DEP-01/02) |
| 4 | Transaction validation (Module 1) | **Built + unit/integration tested** |
| 5 | C&S reports, scheme files incoming/outgoing (Modules 4/5) | **Built + tested**: expected vs actual, delay, status, empty, counts, sequence, regeneration, file-name timestamp, flag vs name, `.ipm`/`.blk` companions |
| 5b | Outgoing file data | **Built + tested**: record-level reconciliation (authorization → outgoing file records) and per-file control totals. IPM / Base II field layouts blocked on DEP-03/04 |
| 6 | Auth ↔ clearing (Module 3) | Built on the reconciler; real matching keys need DEP-03/04/08 |
| 7 | Reconciliation (Module 6) | **Built + tested** (generic keyed reconciler with lifecycle rules) |
| 8 | Accounting (Module 7) | **Built + tested**: TT code / ledger / amount / status / duplicates / orphans / double-entry balance, general ledger, per-ledger statement with roll-forward and opening-balance carry-forward. Real transaction → ledger mapping awaited (DEP-05/17) |
| 8b | Settlement (Module 8) | Reconciliation part built; fee / tax / hold / reserve rules pending DEP-09 → INCOMPLETE |
| 8c | C&S utilities: Journal Voucher, UPI Summary BDF | **Built + tested** (DEP-14/15 for real mapping) |
| 9 | Dashboard (React + TypeScript) | **Built**: KPIs only from executions, module pages, exceptions (filter, triage, CSV/Excel export), lifecycle drill-down, history, configuration / discovery, QA Assist |
| 10 | Scheduling, export, API automation, AI | Cron scheduling, export, Rest Assured API suite built. AI is advisory and **off by default** (needs approval + `ANTHROPIC_API_KEY`) |

## Verification evidence

* Backend: 60 tests (`mvn -B test`), including an end-to-end run where every module's exceptions equal a manifest of
  deliberately injected defects, totals are recomputed independently, the source is unchanged after the run and
  evidence is masked.
* API suite: 14 platform scenarios pass; the 6 business-API groups (payment, refund, void, settlement, reconciliation,
  accounting) are **skipped as NOT CONFIGURED** until their contracts are supplied, so the run verdict is INCOMPLETE.
* Frontend: type-checked, unit tests for formatting, production build served by the backend.

## Definition of done per module

1. Unit tests: positive, negative, boundary, duplicate, missing, invalid-format, amount-mismatch.
2. Integration test against embedded MongoDB with synthetic data and independently calculated expected totals.
3. Completeness equation holds on every test execution.
4. Real-data run signed off against a manual sample once DEP-01/02 are resolved.

## Next actions requested from stakeholders

1. Read-only MongoDB access (DEP-01) → run discovery → confirm the mapping (DEP-02), starting from
   `config-templates/cands-platform-config.template.yml`.
2. Mastercard and Visa specifications (DEP-03/04).
3. Transaction → ledger mapping for the Accounting Entry statement (DEP-05/17), e.g. which ledgers are debited and
   credited for Approved Transaction, Void and Purchase/Sale – Outgoing on *Sundry Suspense Merchant Acquiring*.
4. Report schedule and cut-off times (DEP-06), expected incoming files (DEP-07), settlement rules (DEP-09).
5. Stored values behind the screen labels (e.g. "Successfully Processed", "Completed", "JV NOT YET TRIGGERED").
6. Payment / refund / void / settlement / reconciliation / accounting API contracts for the API automation suite.
