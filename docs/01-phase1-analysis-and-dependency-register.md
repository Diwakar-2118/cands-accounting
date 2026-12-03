# Phase 1 – Analysis & Dependency Register

Status date: 2026-12-03

## 1. What was analysed

| Input | Received? | Notes |
|---|---|---|
| Requirement brief (C&S → Accounting platform, MongoDB addendum) | Yes | Fully decomposed into the rule catalogue (`04-validation-rule-catalogue.md`). |
| Screenshot 1 – Global Search Transactions | **No** | Not present in the workspace. Column list taken from the brief text only (see §2). |
| Screenshot 2 – C&S Reports | **No** | Not present. Column list taken from the brief text only. |
| Mastercard Authorization & Clearing specs | **No** | Module 2 rules cannot be authored. Engine is built; rule catalogue is empty and reported as `NOT_CONFIGURED`. |
| Visa Authorization & Clearing specs | **No** | Same as above. |
| MongoDB access (URI / database / read-only user) | **No** | Collection discovery (`/api/discovery`) is built and will run as soon as `MONGODB_URI` is set. |
| Actual collection names / document structures | **No** | No collection or field name has been invented. All mappings live in configuration and are empty by default. |
| TT code master / approved accounting mapping | **No** | Accounting engine runs only against a configured master; empty master ⇒ `NOT_CONFIGURED`, never PASS. |
| Expected report inventory / schedules | **No** | Report engine reports "completeness cannot be confirmed" until configured. |
| Expected incoming/outgoing file inventory | **No** | Same principle. |
| Settlement cycles, MDR / fee / tax rules | **No** | Module 8 waits on these. |
| Status-value dictionaries (scheme/settlement/payment-release status) | **No** | Rules 9–12 report `NOT_CONFIGURED` until valid values are supplied. |
| Jira / Spira access | **No** | Integration deferred (explicitly allowed by the brief). |

## 2. C&S portal – fields known from the brief

Transaction categories (tabs): Cards, UPI, Netbanking, BNPL, EMI, Wallets, Fee & Others, Cross Border, Hold.

Transaction listing columns: Transaction Date, Merchant Name, MID, Net Amount, Transaction Amount, RRN,
Invoice Number, ARN, Scheme Status, Settlement Status, Payment Release Status, Transaction Type,
Transaction Status, Processor Name.

Reports screen: Date Range, Report Type, Generation Date, File Name, File Status, File Flag, File Time, File Download.

These are used as the **logical field names** of the platform. They are mapped to real MongoDB field paths
in `config/mappings/*.yml` once discovery has been run against the real database.

## 3. Dependency register (blocking items)

| ID | Dependency | Blocks | Owner (to assign) | How the platform behaves until resolved |
|---|---|---|---|---|
| DEP-01 | Read-only MongoDB credentials for the C&S database (`MONGODB_URI`, `MONGODB_DATABASE`, `MONGODB_USERNAME`, `MONGODB_PASSWORD`) | All modules | DBA / Platform | Source status `NOT_CONFIGURED`; every execution is `INCOMPLETE`. |
| DEP-02 | Run discovery and confirm the collection ↔ logical-category mapping | All modules | QA + C&S dev | Mapping status `NOT_CONFIGURED` per logical category. |
| DEP-03 | Mastercard Authorization & Clearing specifications (PDF) | Module 2, Module 3 (scheme keys) | Scheme team | Spec catalogue empty ⇒ `NOT_CONFIGURED`. |
| DEP-04 | Visa Authorization & Clearing specifications (PDF) | Module 2, Module 3 | Scheme team | Same. |
| DEP-05 | Approved TT code master & ledger mapping | Module 7 | Finance / Accounting | `NOT_CONFIGURED`. |
| DEP-06 | Expected report inventory (report type, processor, schedule, cut-off time) | Module 4 | C&S Ops | "Completeness cannot be confirmed". |
| DEP-07 | Expected incoming / outgoing file inventory and naming conventions | Module 5 | C&S Ops | Same. |
| DEP-08 | Reconciliation matching keys and business-date rules per source pair | Module 6 | Recon team | Pair reported `NOT_CONFIGURED`. |
| DEP-09 | Settlement cycle, MDR, fee, tax, hold and reserve rules | Module 8 | Finance | `NOT_CONFIGURED`. |
| DEP-10 | Valid status dictionaries (transaction, scheme, settlement, payment release) per category | Module 1 rules 8–12 | C&S product | `NOT_CONFIGURED`. |
| DEP-11 | RRN / ARN format rules per category and scheme | Module 1 rules 2, 13 | Scheme team | `NOT_CONFIGURED`. |
| DEP-12 | C&S portal screenshots | UI parity check | Requestor | **Partial**: Reports, Scheme Files, Journal Voucher, UPI Summary BDF, Accounting Entry and General Ledger screens supplied (labels only). |
| DEP-13 | Approved monetary representation in MongoDB (Decimal128 vs string vs long-minor-units) | All amount checks | C&S dev | Platform reads all three exactly; `double` values are flagged as a data-type defect (`TXN-TYPE-AMOUNT`). |
| DEP-14 | Journal voucher collection, status values, JV naming tokens | Journal Voucher | C&S dev | Template pre-filled from the screen; stored values to confirm. |
| DEP-15 | UPI summary BDF collection, link to source UPI file, file-name date format | UPI Summary BDF | C&S dev | Date format taken from the screen's file names. |
| DEP-16 | Store of outgoing scheme file records and their matching keys | Outgoing file data | C&S dev | Control totals and record reconciliation configurable; IPM / Base II layouts need DEP-03/04. |
| DEP-17 | Daily ledger balances and the transaction → ledger mapping | Accounting Entry statement | Accounting | Mapping to be supplied by the accounting team. |

## 4. Principles carried into the build

1. **Missing configuration is never a pass.** Every rule returns one of `PASS`, `FAIL`, `NOT_CONFIGURED`,
   `NOT_APPLICABLE`, `NEEDS_CLARIFICATION`, `ERROR`. Only `PASS` counts as passed.
2. **Completeness equation** `fetched = processed + skipped` is enforced on every execution; any skip needs a
   reason; any violation or source failure ⇒ execution `INCOMPLETE`.
3. **Read-only source access.** The source gateway exposes only `find`, `count`, `aggregate`, `listCollections`
   and `listIndexes`; pipelines containing `$out` or `$merge` are rejected in code.
4. **Exact money.** `BigDecimal` everywhere; Decimal128 / string / integer minor units supported; floating point
   is never used for comparisons.
5. **Synthetic data only for demos.** The `demo` profile seeds a database explicitly named `synthetic_cs_demo` with
   synthetic collection names prefixed `syn_`. These are not assumptions about the real schema.
