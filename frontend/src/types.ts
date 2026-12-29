export type RuleSummary = { ruleId: string; description?: string | null; counts: Record<string, number>; note?: string | null };

export type ModuleRun = {
  module: string;
  status: string;
  startedAt?: string;
  endedAt?: string;
  sourceCollections: string[];
  expectedCount?: number | null;
  fetched: number;
  processed: number;
  skipped: number;
  skipReasons: Record<string, number>;
  recordsPassed: number;
  recordsFailed: number;
  recordsNotFullyValidated: number;
  exceptionsRaised: number;
  rules: Record<string, RuleSummary>;
  blockingIssues: string[];
  notes: string[];
  metrics: Record<string, any>; // eslint-disable-line @typescript-eslint/no-explicit-any
};

export type Execution = {
  id: string;
  businessDate: string;
  trigger: string;
  triggeredBy: string;
  dataSource: string;
  configLabel?: string;
  startedAt: string;
  endedAt?: string;
  status: string;
  modules: ModuleRun[];
};

export type ExecutionSummary = {
  id: string;
  businessDate: string;
  status: string;
  trigger: string;
  triggeredBy: string;
  startedAt: string;
  endedAt?: string;
  totalFetched: number;
  totalProcessed: number;
  totalSkipped: number;
  totalPassed: number;
  totalFailed: number;
  completenessHolds: boolean;
  configLabel?: string;
  modules: { module: string; status: string; fetched: number; processed: number; skipped: number; passed: number; failed: number; exceptions: number; blockingIssues: string[] }[];
};

export type Dependency = { id: string; name: string; blocks: string; state: string; detail: string };

export type ExceptionRow = {
  id: string;
  executionId: string;
  businessDate: string;
  module: string;
  ruleId: string;
  severity: string;
  transactionId?: string | null;
  rrn?: string | null;
  arn?: string | null;
  processor?: string | null;
  paymentMethod?: string | null;
  collection?: string | null;
  documentId?: string | null;
  field?: string | null;
  expectedValue?: string | null;
  actualValue?: string | null;
  failureReason?: string | null;
  evidence?: Record<string, unknown> | null;
  ruleSource?: string | null;
  detectedAt: string;
  status: string;
  statusComment?: string | null;
};

export type Me = { username: string; roles: string[] };

export const MODULES: { key: string; label: string; group: string; hidden?: boolean }[] = [
  { key: 'TRANSACTION', label: 'C&S Transactions', group: 'Transactions', hidden: true },
  { key: 'SCHEME_SPEC', label: 'Scheme Spec Validation', group: 'Scheme', hidden: true },
  { key: 'AUTH_CLEARING', label: 'Authorization ↔ Clearing', group: 'Scheme', hidden: true },
  { key: 'INCOMING_FILES', label: 'Scheme Files – Incoming', group: 'Files & Reports' },
  { key: 'OUTGOING_FILES', label: 'Scheme Files – Outgoing', group: 'Files & Reports' },
  { key: 'OUTGOING_FILE_DATA', label: 'Outgoing File Data', group: 'Files & Reports' },
  { key: 'REPORTS', label: 'C&S Reports', group: 'Files & Reports' },
  { key: 'RECONCILIATION', label: 'Reconciliation', group: 'Reconciliation & Accounting' },
  { key: 'ACCOUNTING', label: 'Accounting & Ledgers', group: 'Reconciliation & Accounting' },
  { key: 'SETTLEMENT', label: 'Merchant Settlement', group: 'Reconciliation & Accounting' },
  { key: 'JOURNAL_VOUCHER', label: 'Journal Voucher', group: 'C&S Utilities' },
  { key: 'UPI_BDF', label: 'UPI Processing Summary BDF', group: 'C&S Utilities' },
];

export function moduleLabel(key: string) {
  return MODULES.find((m) => m.key === key)?.label ?? key;
}
