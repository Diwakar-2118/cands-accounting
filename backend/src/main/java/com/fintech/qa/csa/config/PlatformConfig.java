package com.fintech.qa.csa.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Business configuration loaded from the mapping file (YAML). Every section is empty by default:
 * nothing about the real C&S schema, scheme specifications or accounting rules is assumed.
 * Empty sections surface as NOT_CONFIGURED results and in the dependency register.
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public class PlatformConfig {

    /** Free-text label shown on the dashboard, e.g. "SYNTHETIC DEMO CONFIG". */
    public String label;
    /** IANA zone used to turn a business date into a time range. */
    public String businessTimezone = "UTC";

    /** Logical category (e.g. CS_TRANSACTIONS) → physical collection mapping. */
    public Map<String, CategoryMapping> categories = new LinkedHashMap<>();

    public TransactionRules transactionRules = new TransactionRules();
    public AccountingConfig accounting = new AccountingConfig();
    /** Scheme-wise / processor-wise transaction view. Scheme labels come only from these confirmed groups. */
    public TransactionViewConfig transactionView = new TransactionViewConfig();
    public List<TtCodeRule> ttCodeMaster = new ArrayList<>();
    public InventoryConfig reportInventory = new InventoryConfig();
    public InventoryConfig incomingFileInventory = new InventoryConfig();
    public InventoryConfig outgoingFileInventory = new InventoryConfig();
    public List<ReconPairConfig> reconciliationPairs = new ArrayList<>();
    public SchemeConfig scheme = new SchemeConfig();
    public LifecycleConfig lifecycle = new LifecycleConfig();
    /** C&S Utilities → Journal Voucher screen data (one JV per processed scheme file). */
    public JournalVoucherConfig journalVoucher = new JournalVoucherConfig();
    /** C&S Utilities → UPI Processing Summary BDF screen data (BDF generated per UPI payout / MSR file). */
    public BdfConfig upiSummaryBdf = new BdfConfig();
    /** Outgoing scheme file content: control totals per file (record-level matching uses reconciliationPairs). */
    public OutgoingFileDataConfig outgoingFileData = new OutgoingFileDataConfig();
    /** Settlement rules (Module 8) – structure reserved, pending DEP-09. */
    public Map<String, Object> settlement = new LinkedHashMap<>();

    // ------------------------------------------------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = false)
    public static class CategoryMapping {
        /** Physical collection name, as discovered. */
        public String collection;
        public String idField = "_id";
        /** Field holding the business date (Date type unless businessDateFormat is set). */
        public String businessDateField;
        /** When the business date is stored as a string, its java.time pattern, e.g. "yyyy-MM-dd". */
        public String businessDateFormat;
        /** Logical field name → document path (dot notation). */
        public Map<String, String> fields = new LinkedHashMap<>();
        /** Extra static filter (MQL) always applied, e.g. a category discriminator. */
        public Map<String, Object> baseFilter = new LinkedHashMap<>();
        /** Expected BSON type per logical field: string, date, decimal, int, long, objectId, bool. */
        public Map<String, String> expectedTypes = new LinkedHashMap<>();
        /** When integer amounts are stored as minor units, number of decimals. */
        public int minorUnits = 0;
        /** Must be explicitly true to allow a query without a business-date filter. */
        public boolean allowCollectionScan = false;

        public boolean isConfigured() {
            return collection != null && !collection.isBlank() && !isPlaceholder(collection)
                    && !isPlaceholder(businessDateField);
        }

        /** Template placeholders such as "<TBD>" are never used as collection or field names. */
        public static boolean isPlaceholder(String v) {
            return v != null && v.trim().startsWith("<") && v.trim().endsWith(">");
        }

        public String path(String logical) {
            String p = fields == null ? null : fields.get(logical);
            return isPlaceholder(p) ? null : p;
        }
    }

    public static class ReferenceRule {
        public boolean required;
        public String pattern;
    }

    public static class StatusClassification {
        public List<String> success = new ArrayList<>();
        public List<String> failed = new ArrayList<>();
        public List<String> pending = new ArrayList<>();
        /** Settlement status values that mean "settled". */
        public List<String> settled = new ArrayList<>();

        public boolean isConfigured() {
            return !(success.isEmpty() && failed.isEmpty() && pending.isEmpty());
        }
    }

    public static class HoldRules {
        /** Category values that denote hold transactions. */
        public List<String> holdCategories = new ArrayList<>();
        /** Optional logical boolean field marking a hold. */
        public String holdFlagField;
        public List<String> forbiddenSettlementStatuses = new ArrayList<>();
        public List<String> forbiddenPaymentReleaseStatuses = new ArrayList<>();

        public boolean isConfigured() {
            return (!holdCategories.isEmpty() || holdFlagField != null)
                    && !(forbiddenSettlementStatuses.isEmpty() && forbiddenPaymentReleaseStatuses.isEmpty());
        }
    }

    public static class StatusConsistencyRule {
        public String id;
        public String description;
        public String whenField;
        public List<String> whenValues = new ArrayList<>();
        public String thenField;
        public List<String> forbiddenValues = new ArrayList<>();
        public String severity = "HIGH";
    }

    public static class TransactionRules {
        /** Logical category for the transaction source. */
        public String sourceCategory = "CS_TRANSACTIONS";
        /** If non-empty, only these category values are processed; others are skipped with a reason. */
        public List<String> categoriesInScope = new ArrayList<>();
        /** Key: category value or "*". */
        public Map<String, ReferenceRule> rrnRules = new LinkedHashMap<>();
        public Map<String, ReferenceRule> arnRules = new LinkedHashMap<>();
        public String midPattern;
        public List<String> netAmountDeductionFields;
        public boolean treatMissingDeductionAsZero = false;
        public List<String> processors = new ArrayList<>();
        /** Logical field → allowed values (applies to all categories). */
        public Map<String, List<String>> validValues = new LinkedHashMap<>();
        /** Category value → (logical field → allowed values). Overrides validValues. */
        public Map<String, Map<String, List<String>>> validValuesByCategory = new LinkedHashMap<>();
        public List<String> duplicateKey = new ArrayList<>(List.of("transactionId"));
        public List<String> zeroAmountAllowedCategories = new ArrayList<>();
        public StatusClassification statusClassification = new StatusClassification();
        public HoldRules holdRules = new HoldRules();
        public List<StatusConsistencyRule> statusConsistencyRules = new ArrayList<>();
    }

    // ------------------------------------------------------------------------------------------------

    public static class TtCodeRule {
        public String ttCode;
        /** Matches the transaction's transactionType. */
        public String transactionType;
        /** Optional narrowing; null = any. */
        public String processor;
        public String paymentMethod;
        public String debitLedger;
        public String creditLedger;
        /** transactionAmount | netAmount | field:&lt;logicalField&gt; */
        public String amountBasis = "transactionAmount";
        public int entriesPerTransaction = 1;
        /** Reference to the approval (document / version) for traceability. */
        public String source;
    }

    public static class TransactionViewConfig {
        /** Ordered; the first group whose logical field holds one of its values gives the transaction's scheme label. */
        public List<SchemeGroup> schemeGroups = new ArrayList<>();

        public boolean isConfigured() {
            return schemeGroups.stream().anyMatch(SchemeGroup::isConfigured);
        }
    }

    public static class SchemeGroup {
        public String label;
        /** Logical field of the transaction category (e.g. paymentMethod, category). */
        public String field;
        public List<String> values = new ArrayList<>();

        public boolean isConfigured() {
            return label != null && field != null && !values.isEmpty() && !CategoryMapping.isPlaceholder(label)
                    && !CategoryMapping.isPlaceholder(field) && values.stream().noneMatch(CategoryMapping::isPlaceholder);
        }
    }

    public static class AccountingConfig {
        public String transactionCategory = "CS_TRANSACTIONS";
        public String entryCategory = "ACCOUNTING_ENTRIES";
        /** Transaction status values that make a transaction eligible for accounting. */
        public List<String> eligibleTransactionStatuses = new ArrayList<>();
        public List<String> successAccountingStatuses = new ArrayList<>();
        /** Accounting entries are searched in [businessDate + from, businessDate + to]. */
        public int entryDateWindowFromDays = 0;
        public int entryDateWindowToDays = 0;
        /** Logical category with per-ledger daily opening / closing balances (Accounting Entry screen). Optional. */
        public String ledgerBalanceCategory;
        /** Logical field on accounting entries describing the event (e.g. the statement "Description"). */
        public String descriptionField = "description";
    }

    // ------------------------------------------------------------------------------------------------

    public static class ExpectedItem {
        public String id;
        public String name;
        public String reportType;
        public String processor;
        /** Regex the actual file name must match (may contain {yyyyMMdd} which is replaced by the business date). */
        public String fileNamePattern;
        /** ALL or a list of MONDAY…SUNDAY. */
        public List<String> days = new ArrayList<>(List.of("ALL"));
        /** HH:mm local (businessTimezone); generation after it is "delayed". */
        public String cutoffTime;
        /** Days after the business date the item is generated (e.g. 1 for T+1). */
        public int generatedOnDayOffset = 0;
        public boolean allowEmpty = false;
        /** The item may legitimately be generated more than once a day (e.g. several outgoing runs). */
        public boolean allowRegeneration = false;
    }

    /** Timestamp embedded in a file name, e.g. regex "^(\d{7}_\d{2})_" with format "yyDDDHH_mm". */
    public static class FileNameTimestamp {
        public String regex;
        public String format;
        public int toleranceMinutes = 0;
    }

    public static class InventoryConfig {
        /** Logical category holding the actual inventory (reports / files metadata). */
        public String category;
        public List<ExpectedItem> expected = new ArrayList<>();
        public List<String> processedStatuses = new ArrayList<>();
        public List<String> failedStatuses = new ArrayList<>();
        public List<String> downloadedStatuses = new ArrayList<>();
        public List<String> validFlags = new ArrayList<>();
        /** java.time pattern when generationTime is stored as text, e.g. "HH_mm". Default ISO HH:mm[:ss]. */
        public String generationTimeFormat;
        /** Optional: timestamp in the file name must agree with generation date/time (INV-NAME-TIMESTAMP). */
        public FileNameTimestamp fileNameTimestamp;
        /** Optional: regex whose group 1 is the run sequence inside the file name (INV-SEQUENCE). */
        public String fileNameSequenceRegex;
        /** Optional: file flag → text that must appear in the file name (INV-FLAG-NAME). */
        public Map<String, String> flagNameTokens = new LinkedHashMap<>();
        /** Optional: groups of extensions produced together, e.g. [[.ipm, .blk]] (INV-COMPANION). */
        public List<List<String>> companionExtensions = new ArrayList<>();

        public boolean isConfigured() {
            return category != null && !expected.isEmpty();
        }
    }

    // ------------------------------------------------------------------------------------------------

    public static class JournalVoucherConfig {
        /** Logical category holding journal voucher records. */
        public String category;
        /** JV records are read for businessDate + dayOffset. */
        public int dayOffset = 0;
        /** Stored status values meaning the JV is complete. */
        public List<String> completedStatuses = new ArrayList<>();
        /** Stored JV-name values meaning "not yet triggered" (blank names always count). */
        public List<String> notTriggeredJvNames = new ArrayList<>();
        /** File flag value → text the JV name must contain. */
        public Map<String, String> flagNameTokens = new LinkedHashMap<>();
        /** Scheme value → text the JV name must contain. */
        public Map<String, String> schemeNameTokens = new LinkedHashMap<>();
        /** Optional coverage: every source file (matching the pattern) must have a JV. */
        public String sourceFileCategory;
        public int sourceDayOffset = 0;
        public String sourceFileNamePattern;
        public String linkField = "fileName";
        public String sourceLinkField = "fileName";
    }

    public static class BdfConfig {
        public String category;
        public int dayOffset = 0;
        /** Values (besides boolean true) meaning the BDF was generated. */
        public List<String> generatedValues = new ArrayList<>();
        /** Regex whose group 1 is the date inside the file name. */
        public String fileNameDateRegex;
        /** java.time patterns (English) tried in order to parse that date, e.g. d-MMMM-yyyy, d-MMM-yyyy. */
        public List<String> fileNameDateFormats = new ArrayList<>();
        public String sourceFileCategory;
        public int sourceDayOffset = 0;
        public String sourceFileNamePattern;
        public String linkField = "fileName";
        public String sourceLinkField = "fileName";
    }

    public static class OutgoingFileDataConfig {
        /** Logical category with the records written into outgoing scheme files. */
        public String recordCategory;
        public int recordDayOffset = 0;
        /** Logical category with outgoing file metadata (record count / control amount). */
        public String fileCategory;
        public int fileDayOffset = 0;
        /** Logical field on records naming their file, and on files holding the file name. */
        public String recordFileField = "fileName";
        public String fileNameField = "fileName";
        public String recordAmountField = "transactionAmount";
        /** Logical fields on the file metadata; leave null when not stored. */
        public String fileRecordCountField = "recordCount";
        public String fileAmountField;
        /** Only files whose name matches are control-checked (e.g. data files, not companion block files). */
        public String fileNamePattern;
    }

    // ------------------------------------------------------------------------------------------------

    public static class ReconSide {
        public String category;
        public String label;
        public List<String> keyFields = new ArrayList<>();
        public String amountField;
        public String currencyField;
        public String typeField;
        public String dateField;
        public String drCrField;
        public List<String> debitValues = new ArrayList<>();
        public List<String> creditValues = new ArrayList<>();
        /** Logical field → allowed values. */
        public Map<String, List<String>> filter = new LinkedHashMap<>();
    }

    public static class LifecycleRules {
        public List<String> reversalTypeValues = new ArrayList<>();
        public List<String> refundTypeValues = new ArrayList<>();
        public boolean partialAllowed = false;
        /** Right-side record later than this many days after the left date ⇒ LATE. */
        public Integer lateAfterDays;
        /** Left record without counterpart younger than this many days ⇒ PENDING rather than missing. */
        public Integer pendingWithinDays;
    }

    public static class ReconPairConfig {
        public String name;
        /** Module the results belong to: RECONCILIATION, AUTH_CLEARING, SETTLEMENT. */
        public String module = "RECONCILIATION";
        public String description;
        public ReconSide left = new ReconSide();
        public ReconSide right = new ReconSide();
        public int rightDateOffsetFromDays = 0;
        public int rightDateOffsetToDays = 0;
        public String amountTolerance = "0";
        public LifecycleRules lifecycle;
    }

    // ------------------------------------------------------------------------------------------------

    public static class SchemeConfig {
        /** Directory with spec rule JSON files (each rule carries document / section / page). */
        public String specsDirectory;
        /** Scheme → logical categories whose records are validated against that scheme's rules. */
        public Map<String, List<String>> categoriesByScheme = new LinkedHashMap<>();
    }

    public static class LifecycleConfig {
        /** Stage → logical categories searched for the transaction during drill-down. */
        public Map<String, List<String>> stageCategories = new LinkedHashMap<>();
        /** Logical field used to look the transaction up in downstream categories. */
        public String lookupField = "transactionId";
        /** Status classes (FAILED, PENDING) for which downstream stages are NOT_APPLICABLE. */
        public List<String> skipDownstreamForStatusClasses = new ArrayList<>();
        /** Stage → transaction category values for which the stage applies; absent = all categories. */
        public Map<String, List<String>> stageAppliesToCategories = new LinkedHashMap<>();
    }
}
