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

## Run on real data (local)

Requirements: Java 17+, Maven 3.9+, Node 20+, Git Bash. Build once, then start:

```bash
cd frontend && npm ci && npm run build && cd ../backend && mvn -B package -DskipTests && cd ..
scripts/run-local.sh
```

The script starts a local MongoDB for the platform's **own** data (executions, exceptions, audit, saved configuration) in
`local-run/appdb`. On first run it creates `local-run/.env` with an `admin` login and an encryption key; the password is in
`local-run/admin-password.txt`. `local-run/` is git-ignored. Then open http://localhost:8080 and go to **Configuration**:

1. **C&S source database** – enter the connection string, database and a **read-only** user, *Test connection*, then
   *Save & connect*. The test lists the collections and warns if the user can write. The password is never shown again
   and is saved only encrypted with `PLATFORM_SECRET_KEY`.
2. **Data mapping** – *Load template*, fill collections / fields / statuses / schemes / processors / TT codes using
   **Run discovery**, *Validate*, *Save as new version*. Every version is kept and audited. Anything left `<TBD>` stays
   NOT CONFIGURED.
3. Run a validation from the Dashboard. Until both are done, every module reports what is missing – no numbers are shown.

All dates and times on screen are **Indian Standard Time (IST)**; the default business date is yesterday in India.

## Environments (QA / UAT) and live sync

*Configuration → 1. Environments* holds one entry per environment (QA, UAT, …): the source MongoDB connection
string (read-only user), optional CA file and client certificate + key PEM (or `tlsCAFile` / `tlsCertificateKeyFile`
in the connection string, which the platform extracts because the Java driver ignores them), the application URLs,
and live sync. Connection strings with credentials and passwords are stored only encrypted (`PLATFORM_SECRET_KEY`)
and are never sent back to the browser.

The selector in the top bar switches the platform between environments (QA analysts and admins). Executions are
tagged with their environment and the dashboard shows only the active one. With live sync on, the validation for
today's business date (IST) re-runs from that database every N minutes and the dashboard follows it. It is read-only,
like every other run, and it waits while the database is unreachable, no mapping is saved, or a run is in progress.
`tlsAllowInvalidCertificates=true` turns off server-certificate checks; the connection test warns about it.

## Run on real data (server)

1. Set the environment variables below (for example from a secret store). Never put them in files in this repository.
   The mapping can come from `PLATFORM_CONFIG_FILE` (read-only on the page) or be saved on the Configuration page.

| Variable | Purpose |
|---|---|
| `MONGODB_URI`, `MONGODB_DATABASE`, `MONGODB_USERNAME`, `MONGODB_PASSWORD` | Read-only source C&S database (or set it on the Configuration page) |
| `APP_MONGODB_URI` | The platform's own database (executions, exceptions, audit, configuration) |
| `PLATFORM_CONFIG_FILE` | Optional path to a mapping file (otherwise saved on the Configuration page) |
| `PLATFORM_SECRET_KEY` | Encrypts secrets saved from the Configuration page |
| `PLATFORM_ADMIN_USER` / `PLATFORM_ADMIN_PASSWORD_HASH` (and the analyst / viewer equivalents) | Users; bcrypt hashes such as `{bcrypt}$2a$...` |
| `PLATFORM_SCHEDULE_CRON`, `PLATFORM_SCHEDULE_ZONE` (default `Asia/Kolkata`) | Optional scheduled run |
| `PLATFORM_AI_ENABLED`, `ANTHROPIC_API_KEY` | Optional, only after approval |

```bash
cd backend && mvn -B package && java -jar target/cs-accounting-validation-0.1.0-SNAPSHOT.jar
```

## Demo / automated tests only (synthetic data)

The `demo` profile (embedded MongoDB + synthetic data with injected defects) is used **only** by the automated tests and
for demonstrations: `cd backend && mvn -Pdemo spring-boot:run -Dspring-boot.run.profiles=demo`. It never runs by default.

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

### C&S transaction search (feature file)

`api-tests/src/test/resources/features/cands_transaction_search.feature` logs in to UAM, sends the `access_token` as
`Authorization: Bearer` to `POST /api/cands/transaction/search` for the dates and status in its Examples table, fetches
every page, and checks that the number of records equals `totalCount`, that ids are unique, and that every record has
the requested date and status. It then counts records and amounts per `platformType`, per `schemeCode`, per scheme
group (Card schemes, RuPay, UPI, EMI, BNPL, Wallets, Netbanking: edit the table), and per platform × scheme. A
`schemeCode` that is in no group is reported as "Not grouped".

```bash
cd api-tests
export UAM_USERNAME=… UAM_PASSWORD=…        # optional: UAM_BASE_URL, CANDS_BASE_URL, CANDS_PAGE_SIZE (default 100)
mvn -B test -Dtest=RunCandsFeaturesTest
```

Reports: `target/cands-report/index.html` (counts and amounts only, with no customer or card fields),
`summary.json`, and Cucumber's `cucumber.html`.

## Documentation

- [Phase 1 analysis & dependency register](docs/01-phase1-analysis-and-dependency-register.md)
- [Architecture](docs/02-architecture.md)
- [MongoDB data mapping](docs/03-mongodb-data-mapping.md)
- [Validation rule catalogue](docs/04-validation-rule-catalogue.md)
- [Implementation plan & status](docs/05-implementation-plan.md)
