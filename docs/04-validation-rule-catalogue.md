# Validation Rule Catalogue

Outcome values: `PASS`, `FAIL`, `NOT_CONFIGURED`, `NOT_APPLICABLE`, `NEEDS_CLARIFICATION`, `ERROR`.
Severity: Critical / High / Medium / Low (defaults below, overridable in config).
"Config" = what must be supplied before the rule can produce PASS/FAIL.

## Module 1 – Transaction validation (implemented)

| Rule ID | Brief # | Check | Severity | Config needed |
|---|---|---|---|---|
| TXN-001 | 1 | Transaction ID present and non-blank | Critical | mapping `transactionId` |
| TXN-002 | 2 | RRN present when required for category and matches configured pattern | High | `rrnRules[category]` (DEP-11) |
| TXN-003 | 3 | MID present and matches configured pattern / merchant master | High | `midPattern` or merchant master |
| TXN-004 | 4 | Merchant name present and equals merchant master name for MID | Medium | merchant master (optional; otherwise presence only) |
| TXN-005 | 5 | Transaction amount present, exact decimal, > 0 (or ≥ 0 for configured categories), scale ≤ currency exponent | Critical | mapping |
| TXN-006 | 6 | Net amount = transaction amount − Σ configured deductions (exact) | High | `netAmountFormula.deductionFields` |
| TXN-007 | 7 | Processor name in configured processor list | High | `processors` |
| TXN-008 | 8 | Transaction type in valid values for category | Medium | `validValues.transactionType` (DEP-10) |
| TXN-009 | 9 | Transaction status valid | High | `validValues.transactionStatus` |
| TXN-010 | 10 | Scheme status valid | Medium | `validValues.schemeStatus` |
| TXN-011 | 11 | Settlement status valid | High | `validValues.settlementStatus` |
| TXN-012 | 12 | Payment release status valid | High | `validValues.paymentReleaseStatus` |
| TXN-013 | 13 | ARN present where category requires it, pattern match | High | `arnRules[category]` (DEP-11) |
| TXN-014 | 14 | Duplicate records (configurable duplicate key; default transactionId) | Critical | `duplicateKey` |
| TXN-015 | 15 | Missing records: pre-count vs fetched; downstream presence (via Module 6) | Critical | — |
| TXN-016 | 16 | Failed / pending classified separately (classification, not a defect) | Info | `statusClassification` |
| TXN-017 | 17 | Hold txns must not carry a "settled"/"released" status | Critical | `holdRules.forbiddenSettlementStatuses` |
| TXN-TYPE-* | MongoDB §3 | BSON type of mapped field matches expected type (e.g. amount not `double`) | Medium | mapping |
| TXN-CROSS-STATUS | — | Status consistency (e.g. txn Failed but settlement Settled) | High | `statusConsistencyRules` |

## Module 2 – Mastercard / Visa specification rules (engine implemented, catalogue empty)

Rules are loaded from `config/specs/*.json`. Each rule **must** carry `scheme`, `messageType`, `field`, `check`,
`source.document`, `source.section`, `source.page`. Rules with `status: NEEDS_CLARIFICATION` are reported but never
pass or fail. Supported checks: `PRESENCE`, `LENGTH_FIXED`, `LENGTH_MAX`, `FORMAT_REGEX`, `VALID_VALUES`,
`CONDITIONAL_PRESENCE`, `NUMERIC`, `CURRENCY_ISO`. No rule is authored until DEP-03 / DEP-04 are supplied.

## Module 3 – Authorization ↔ clearing matching (engine implemented on generic reconciler)

| Result code | Meaning |
|---|---|
| MATCHED | Keys and amount/currency agree |
| AUTH_NO_CLEARING | Auth present, clearing missing (after configured presentment window → defect; inside window → PENDING) |
| CLEARING_NO_AUTH | Clearing present, auth missing |
| AMOUNT_MISMATCH | Amounts differ and no configured partial/adjustment tolerance applies |
| PARTIAL_CLEARING | Clearing < auth and partial clearing allowed for the type (not a defect) |
| CURRENCY_MISMATCH / REFERENCE_MISMATCH | As named |
| DUPLICATE_AUTH / DUPLICATE_CLEARING | Key appears more than once |
| REVERSED / REFUND | Classified via configured type values (not a defect) |
| LATE_PRESENTMENT | Clearing date − auth date > configured window |

## Module 4 / 5 – Report & file inventory (implemented: one inventory engine)

| Rule ID | Check |
|---|---|
| INV-MISSING | Expected item not found in actual inventory for business date |
| INV-DUPLICATE | More than one actual item matches one expected item |
| INV-UNEXPECTED | Actual item not matching any expected item |
| INV-DELAYED | Generation time after configured cut-off |
| INV-STATUS | File status not in configured "processed" values |
| INV-FLAG | File flag not in configured valid values |
| INV-EMPTY | File size / record count zero when not allowed |
| INV-COUNT | Record count ≠ trailer / DB record count (where both available) |
| INV-NOT-CONFIGURED | Inventory missing ⇒ completeness cannot be confirmed |

Lifecycle columns shown per expected item: Expected → Generated → Downloaded → Validated → Processed → Failed.

## Module 6 – Reconciliation (generic engine implemented)

Per configured pair (left/right category, keys, amount, currency, business-date rule):
counts and totals both sides, matched, unmatched-left, unmatched-right, duplicate-left/right, amount mismatch,
currency mismatch. Reason codes: `RC-MISSING-RIGHT`, `RC-MISSING-LEFT`, `RC-DUP-LEFT`, `RC-DUP-RIGHT`,
`RC-AMOUNT`, `RC-CURRENCY`.

## Module 7 – Accounting (implemented)

| Rule ID | Check |
|---|---|
| ACC-MISSING | Eligible transaction has no accounting entry for an expected TT code |
| ACC-DUPLICATE | More entries than expected for a (txn, TT code) |
| ACC-TTCODE | Entry TT code not in the expected set for the txn type |
| ACC-DEBIT-LEDGER / ACC-CREDIT-LEDGER | Ledger ≠ master |
| ACC-DEBIT-AMOUNT / ACC-CREDIT-AMOUNT | Amount ≠ expected amount (per master `amountBasis`) |
| ACC-STATUS | Accounting status not in configured success values |
| ACC-INELIGIBLE | Entry exists for a transaction that is not eligible |
| ACC-COUNT | Total entries ≠ expected entries |
| ACC-ORPHAN | Accounting entry references an unknown transaction |
| ACC-NOT-CONFIGURED | No TT master ⇒ module cannot pass |

## Module 8 – Merchant settlement (pending DEP-09)

Settlement amount = Σ net − refunds − reversals − hold − reserve (formula configurable); fee/tax recomputation;
account mapping; cycle T+n date check; duplicates; status mismatch.

## Additions from the C&S portal screens (implemented, configuration-driven)

Screens supplied: Reports, Scheme Files, Journal Voucher, UPI Summary BDF, Accounting Entry, General Ledger. They show
display labels only; stored field names and values come from the mapping file (see
`config-templates/cands-platform-config.template.yml`).

### Scheme files and C&S reports (inventory engine)

| Rule ID | Check | Config |
|---|---|---|
| INV-NAME-TIMESTAMP | Timestamp in the file name agrees with generation date/time (e.g. `2633716_13…` = 2026, day 337, 16:13) within a tolerance | `fileNameTimestamp {regex, format, toleranceMinutes}` |
| INV-FLAG-NAME | File flag agrees with the name (OUTGOING_MC ↔ MASTER, OUTGOING_VISA ↔ VISA) | `flagNameTokens` |
| INV-COMPANION | Files produced together exist together (`.ipm` + `.blk`) | `companionExtensions` |
| INV-SEQUENCE | Run sequence in the name (`_01`, `_02`…) has no gap or repeat per type / flag / extension | `fileNameSequenceRegex` |
| INV-DUPLICATE | Not raised when `allowRegeneration` is set (several runs a day); the latest run is validated | `expected[].allowRegeneration` |

### Outgoing file data

| Rule ID | Check |
|---|---|
| RC-* (OUTGOING_FILE_DATA pairs) | Every eligible record is written once into the outgoing file with the same amount / currency |
| OFD-RECORD-COUNT | File's declared record count = records stored for that file |
| OFD-AMOUNT-TOTAL | File's control amount = sum of its records (when stored) |
| OFD-UNKNOWN-FILE | Records reference an existing outgoing file |

IPM / Base II field positions, lengths and values are **not** checked here: they require the scheme specifications
(DEP-03/04) and belong to the SCHEME_SPEC module.

### Journal voucher

| Rule ID | Check |
|---|---|
| JV-TRIGGERED | JV name present and not a "not yet triggered" value |
| JV-STATUS | Status in `completedStatuses` |
| JV-FLAG / JV-SCHEME | JV name carries the token of the file flag (`_INTL_` / `_DOM_`) and scheme (`_MC_` / `_VC_`), and no other one |
| JV-DUPLICATE-NAME | One JV name is not reused for different files |
| JV-DUPLICATE-FILE | One JV record per file |
| JV-MISSING | Every processed source scheme file has a JV |

### UPI summary BDF

| Rule ID | Check |
|---|---|
| BDF-GENERATED | BDF generated |
| BDF-FILE-DATE | File date = date in the file name (e.g. `…_27-October-2026_…`) |
| BDF-PROCESSED-ORDER | Processed on or after the file date |
| BDF-DUPLICATE | File listed once |
| BDF-MISSING | Every UPI MSR / payout source file has a BDF record |

### Accounting entry statement

| Rule ID | Check |
|---|---|
| ACC-LEDGER-ROLLFORWARD | Per ledger: opening + debits − credits = stored closing balance (DR positive) |
| ACC-LEDGER-OPENING | Today's opening balance = previous day's closing balance |

The statement (opening balance, one row per description with debit/credit counts and amounts, running balance) is
recomputed from the accounting entries; the transaction → ledger rules themselves remain the TT code master (DEP-05).
