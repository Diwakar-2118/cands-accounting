# MongoDB Data Mapping

> No collection or field names in this document are assumptions about the real C&S database.
> The "Physical" columns are filled **only** from `/api/discovery` output reviewed with the C&S team.

## 1. Discovery procedure

1. Set `MONGODB_URI`, `MONGODB_DATABASE`, `MONGODB_USERNAME`, `MONGODB_PASSWORD` (read-only role).
2. `GET /api/discovery?sampleSize=200` returns, per collection:
   estimated count, sampled field paths (nested + array paths), BSON type distribution per path,
   presence ratio, and indexes. The snapshot is stored in the application DB for diffing.
3. Fill `config/platform-mappings.yml` and re-run; the Dependency Register turns green per category.
4. Unmapped logical fields used by an enabled rule surface as `NOT_CONFIGURED`.

## 2. Logical categories → physical collections

| Logical category | Physical collection | Business-date field | Key fields | Status |
|---|---|---|---|---|
| CS_TRANSACTIONS | _to be discovered_ | | | DEP-02 |
| CARD_TRANSACTIONS | _to be discovered_ (may be same collection with a category filter) | | | DEP-02 |
| UPI_TRANSACTIONS | _to be discovered_ | | | DEP-02 |
| PROCESSOR_TRANSACTIONS | _to be discovered_ | | | DEP-02 |
| MC_AUTHORIZATION | _to be discovered_ | | | DEP-02/03 |
| MC_CLEARING | _to be discovered_ | | | DEP-02/03 |
| VISA_AUTHORIZATION | _to be discovered_ | | | DEP-02/04 |
| VISA_CLEARING | _to be discovered_ | | | DEP-02/04 |
| INCOMING_FILES | _to be discovered_ | | | DEP-02/07 |
| OUTGOING_FILES | _to be discovered_ | | | DEP-02/07 |
| SCHEME_REPORTS (C&S reports) | _to be discovered_ | | | DEP-02/06 |
| RECONCILIATION | _to be discovered_ | | | DEP-02/08 |
| ACCOUNTING_ENTRIES | _to be discovered_ | | | DEP-02/05 |
| MERCHANT_SETTLEMENT | _to be discovered_ | | | DEP-02/09 |
| REFUNDS / REVERSALS / HOLD | _to be discovered_ | | | DEP-02 |

## 3. Logical field dictionary (from the C&S portal columns in the brief)

| Logical field | Meaning | Expected BSON type (to confirm, DEP-13) |
|---|---|---|
| transactionId | Unique C&S transaction identifier | string |
| transactionDate | Transaction date/time | date |
| category | Cards / UPI / Netbanking / BNPL / EMI / Wallets / Fee & Others / Cross Border / Hold | string |
| merchantName | Merchant name | string |
| mid | Merchant ID | string |
| transactionAmount | Gross amount | Decimal128 / string / long (minor units) |
| netAmount | Net amount after deductions | same as above |
| deductions | Optional components used to recompute net (MDR, fee, tax …) | same as above |
| currency | ISO 4217 code | string |
| rrn | Retrieval reference number | string |
| invoiceNumber | Invoice number | string |
| arn | Acquirer reference number | string |
| schemeStatus / settlementStatus / paymentReleaseStatus / transactionStatus | Lifecycle statuses | string |
| transactionType | Completion / Void / Refund / … | string |
| processorName | Processor | string |
| paymentMethod | Visa / Mastercard / UPI / … | string |
| cardNumber | PAN or token (masked in evidence) | string |

## 4. Monetary representation

`MoneyReader` accepts Decimal128, string decimal, Int32/Int64 (with configurable `minorUnits` scale) and BigDecimal.
`Double` is converted via its decimal string **and** raises `TXN-TYPE-AMOUNT` (data-type defect) so floating-point
storage is visible. All sums use `$toDecimal` in aggregation pipelines and `BigDecimal` in Java.

## 5. Index expectations (for production-safe queries)

Every enabled category must have an index whose prefix includes the `businessDateField`. Discovery flags categories
without one (`DISC-NO-DATE-INDEX`) and the engine refuses unbounded scans unless `allowCollectionScan: true`
is explicitly set for that category.
