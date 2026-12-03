# cands-accounting

**C&S → Accounting Validation & Reconciliation Platform.** This is a read-only QA platform. It validates the payment
lifecycle stage by stage:

- C&S transactions
- scheme authorization and clearing
- scheme incoming and outgoing files, including the data inside outgoing files
- C&S reports
- reconciliation
- accounting (TT codes, ledgers, ledger statements)
- merchant settlement
- the C&S utilities (Journal Voucher, UPI Summary BDF)

Results appear on a dashboard with an exception workflow.

> **Status:** verified against synthetic demo data only. Using it on real data needs read-only MongoDB access and a
> confirmed mapping. See [docs/05-implementation-plan.md](docs/05-implementation-plan.md) and the dependency register
> on the dashboard.

## Principles

- **Read-only.** The source gateway only reads. Aggregations containing `$out` or `$merge` are rejected. Accounting
  entries are never generated, modified or posted.
- **Nothing is invented.** Collection names, field names, status values and Mastercard / Visa rules all come from
  configuration (`PLATFORM_CONFIG_FILE`). Anything missing reports **NOT_CONFIGURED**, and its module reports
  **INCOMPLETE**, never success.
- **Completeness.** Every module must satisfy `fetched = processed + skipped`, and every skipped record carries a reason.
- **Exact money.** Amounts use `BigDecimal` / Decimal128. Floating-point values in the source are flagged as defects.
- **Security.** RBAC roles are VIEWER, QA_ANALYST and ADMIN. Every user action is audit-logged. Card numbers are masked
  and CVV / PIN / track data is stripped from evidence. No credentials are kept in the repository.
- **AI is advisory and off by default.** When enabled, it can suggest test scenarios and enrich bug reports, but it never
  changes a validation result.

## Modules

| Module | What it checks |
|---|---|
| C&S Transactions | IDs, RRN/ARN, merchant, amounts, statuses, duplicates, totals cross-checked with a MongoDB aggregation |
| Scheme Spec Validation | Mastercard / Visa field rules with document / section / page traceability (needs the specs) |
| Authorization ↔ Clearing | Keyed reconciliation with lifecycle rules (partial, reversal, refund, late) |
| Scheme Files – Incoming / Outgoing, C&S Reports | Expected vs actual, delay, status, empty files, counts, sequence, regeneration, file-name timestamp, flag vs name, `.ipm` + `.blk` companions |
| Outgoing File Data | Every eligible record written once with the right amount, plus per-file record-count and control-amount totals |
| Reconciliation / Settlement | Configurable pairs; settlement fee/tax rules pending |
| Scheme & Processor Transactions | Transactions per scheme (Mastercard, Visa, RuPay, UPI, BNPL, Wallets, Cross-border, Netbanking – mapped in `transactionView.schemeGroups`) and per processor; click to list them with success / failed status and whether each is in accounting |
| Accounting & Ledgers | TT code, ledgers, amounts, status, duplicates, orphans, double-entry balance, general ledger, per-ledger statement with roll-forward and carry-forward |
| Journal Voucher | JV triggered / completed, flag and scheme vs JV name, reused JV names, files without a JV |
| UPI Summary BDF | BDF generated, file date vs date in the name, processing order, duplicates, files without a BDF |

## Run the demo (synthetic data, embedded MongoDB)

Requirements: Java 17+, Maven 3.9+, Node 20+.

```bash
cd frontend && npm ci && npm run build          # builds the UI into the backend's static resources
cd ../backend && mvn -Pdemo spring-boot:run -Dspring-boot.run.profiles=demo
```

Open http://localhost:8080 and sign in with one of the demo-only users: `admin / admin-demo`,
`analyst / analyst-demo` or `viewer / viewer-demo`. The demo database `synthetic_cs_demo` contains deliberately
injected defects. Run a validation for yesterday's date from the dashboard.

For UI development, run `npm run dev` in `frontend/`. It proxies `/api` to port 8080.

## Run against a real environment

1. Copy `config-templates/cands-platform-config.template.yml`. Confirm every `<TBD>` / `CONFIRM` item using
   **Configuration & Dependencies → Run discovery**. Placeholders are treated as unmapped.
2. Set the environment variables below (for example from a secret store). Never put them in files in this repository.

| Variable | Purpose |
|---|---|
| `MONGODB_URI`, `MONGODB_DATABASE`, `MONGODB_USERNAME`, `MONGODB_PASSWORD` | Read-only source C&S database |
| `APP_MONGODB_URI` | The platform's own database (executions, exceptions, audit) |
| `PLATFORM_CONFIG_FILE` | Path to the confirmed configuration file |
| `PLATFORM_ADMIN_USER` / `PLATFORM_ADMIN_PASSWORD_HASH` (and the analyst / viewer equivalents) | Users; bcrypt hashes such as `{bcrypt}$2a$...` |
| `PLATFORM_SCHEDULE_CRON` | Optional scheduled run |
| `PLATFORM_AI_ENABLED`, `ANTHROPIC_API_KEY` | Optional, only after approval |

```bash
cd backend && mvn -B package && java -jar target/cs-accounting-validation-0.1.0-SNAPSHOT.jar
```

## Tests

```bash
cd backend && mvn -B test        # unit + end-to-end (embedded MongoDB, injected-defect manifest)
cd frontend && npm test
cd api-tests && mvn -B test      # Java + Rest Assured against PLATFORM_API_BASE_URL (default http://localhost:8080)
```

The suite first logs in to UAM (`POST /api/uam/auth/login`, base URL `UAM_BASE_URL`, default the QA host) with
`UAM_USERNAME` / `UAM_PASSWORD` from the environment, and keeps the returned `access_token` in memory. A scenario with
`bearer: uamToken` sends it as `Authorization: Bearer …`. Tokens and passwords are redacted from the report. Without the
two variables the login is skipped as NOT CONFIGURED. The UAM host must be reachable from the runner (VPN / allow-list).

The API suite reads its scenarios from `api-tests/src/test/resources/api-scenarios.yml`. It writes
`target/api-report/index.html`, a run summary with requests, assertions, failures, skips and timings, and
`summary.json`. The payment, refund, void, settlement, reconciliation and accounting API groups are **skipped as NOT
CONFIGURED** until their contracts are supplied, so a run with skips is reported as INCOMPLETE.

## Documentation

- [Phase 1 analysis & dependency register](docs/01-phase1-analysis-and-dependency-register.md)
- [Architecture](docs/02-architecture.md)
- [MongoDB data mapping](docs/03-mongodb-data-mapping.md)
- [Validation rule catalogue](docs/04-validation-rule-catalogue.md)
- [Implementation plan & status](docs/05-implementation-plan.md)
