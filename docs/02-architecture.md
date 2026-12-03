# Architecture

## 1. Logical lifecycle and validation stages

```
Payment Txn → Processor → C&S Processing → [S1 Transaction Validation]
  → [S2 Scheme Authorization] → [S3 Scheme Clearing] → [S4 Incoming/Outgoing Files]
  → [S5 C&S Reports] → [S6 Reconciliation] → [S7 Accounting] → [S8 Merchant Settlement]
  → Final End-to-End Report
```

Each stage has an independent `StageStatus` per transaction:
`PASS | FAIL | PENDING | NOT_APPLICABLE | NOT_CONFIGURED | NOT_RUN`.
A transaction is **end-to-end complete** only when every applicable stage is `PASS`. `Transaction Status = Success`
on its own is never enough.

## 2. Component view

```
                ┌──────────────────────── React + TS dashboard (frontend/) ─────────────────────────┐
                │ Dashboard │ Transactions │ Reports │ Recon │ Accounting │ Exceptions │ Specs │ …   │
                └──────────────────────────────────────┬───────────────────────────────────────────┘
                                                       │ REST (HTTP Basic / role based)
┌──────────────────────────────── Spring Boot backend (backend/) ──────────────────────────────────┐
│ api/            REST controllers (read-only for business data)                                   │
│ execution/      Execution orchestration, completeness accounting, history                        │
│ modules/                                                                                         │
│   transaction/  Module 1 – rules 1–17, cursor-paged extraction, duplicate detection              │
│   scheme/       Module 2 – spec-driven rule engine (rules carry document/section/page)           │
│   matching/     Module 3 – auth ↔ clearing (built on generic reconciler + lifecycle classifiers)  │
│   report/       Module 4 – expected vs actual report inventory                                   │
│   file/         Module 5 – incoming / outgoing file inventory (same inventory engine)            │
│   recon/        Module 6 – generic keyed reconciler (counts, totals, reason codes)               │
│   accounting/   Module 7 – TT code master, expected vs actual entries                            │
│   settlement/   Module 8 – settlement rules (pending DEP-09)                                     │
│ exception/      Module 10 – exception store, filters, CSV/Excel export                           │
│ discovery/      MongoDB schema discovery (collections, fields, BSON types, indexes)              │
│ source/         ReadOnlyMongoGateway  ── read-only ──►  C&S MongoDB (MONGODB_URI)                │
│ config/         Platform properties, mapping registry, dependency register                       │
│ app store       Spring Data MongoDB ──►  Application MongoDB (APP_MONGODB_URI)                   │
└──────────────────────────────────────────────────────────────────────────────────────────────────┘
```

Two MongoDB connections are kept separate:

| Connection | Env vars | Access | Holds |
|---|---|---|---|
| Source (C&S business data) | `MONGODB_URI`, `MONGODB_DATABASE`, `MONGODB_USERNAME`, `MONGODB_PASSWORD` | Read-only, enforced in code and expected at the DB role level | Transactions, auth, clearing, files, reports, recon, accounting, settlement |
| Application | `APP_MONGODB_URI` | Read/write | Executions, exceptions, audit log, discovery snapshots |

## 3. Configuration model (no invented schema)

`config/platform-mappings.yml` (path via `PLATFORM_MAPPING_FILE`) declares, per **logical category**:

```yaml
categories:
  CS_TRANSACTIONS:            # logical name from the brief
    collection: <discovered>  # empty until discovery is confirmed
    idField: _id
    businessDateField: <discovered>
    fields:                   # logical field -> document path (dot notation, nested allowed)
      transactionId: <discovered>
      rrn: <discovered>
      ...
```

Rules, valid-value dictionaries, TT code master, report/file inventories, reconciliation pairs and scheme spec rules
are all configuration. Anything absent surfaces in the **Dependency Register** API and on the dashboard.

## 4. Execution model

1. `POST /api/executions` (manual) or scheduler (cron from config) creates an `Execution` with business date and modules.
2. Each module streams source documents using `_id`-ordered cursor pagination with `batchSize`, plus a
   pre-count (`countDocuments` with the same filter). Post-run: `expected == fetched` else `INCOMPLETE`.
3. Each document is either processed (rules evaluated) or skipped with a reason. `fetched = processed + skipped`.
4. Failed rule ⇒ `ExceptionRecord` (collection, document id, txn ref, rule, expected, actual, severity, execution id).
5. Execution status: `SUCCESS` (complete, zero failures), `COMPLETED_WITH_FAILURES`, `INCOMPLETE`
   (source/config/skip/count problems), `FAILED` (unexpected error).

## 5. Security

* HTTP Basic auth with roles `VIEWER`, `QA_ANALYST`, `ADMIN` (users and BCrypt hashes from env vars; demo users only in `demo` profile).
* Card numbers masked (first 6 / last 4) before storage in exceptions; CVV-like fields are never copied into evidence (deny-list).
* Audit log of every execution trigger and export.
* No credentials in code or logs; Mongo URIs redacted in status endpoints.

## 6. AI assistance (Phase 10)

AI is advisory only: explanations, classification suggestions, daily summary. It reads exception records and
never changes deterministic results or business data.
