/**
 * Transaction links stay inside the tab they are opened from: from Payments they open /payments/transactions
 * (the Payments tab stays selected), from the Dashboard /dashboard/transactions, and so on. Only the Transactions
 * tab itself uses /cands-transactions.
 */
const TABS: Record<string, string> = {
  dashboard: 'Dashboard', payments: 'Payments', 'payment-files': 'Payment Files', reports: 'Reports',
  'scheme-files': 'Scheme Files', 'upi-summary-bdf': 'UPI Processing Summary BDF', 'accounting-entry': 'Accounting Entry',
  'accounting-ledger': 'Accounting Ledger', exceptions: 'Exceptions', executions: 'Execution History', 'qa-assist': 'Test & Bug Generation',
};

/** The tab the page belongs to (from the current hash URL), or null on the Transactions tab and other pages. */
export function currentTab(): string | null {
  const path = (window.location.hash.replace(/^#/, '') || '/').split('?')[0];
  const seg = path.split('/')[1] || 'dashboard';
  return seg in TABS ? seg : null;
}

/** Base path of the transaction list in the current tab. */
export const txnBase = () => {
  const tab = currentTab();
  return tab ? `/${tab}/transactions` : '/cands-transactions';
};

/** Back link to the tab the transactions were opened from. */
export const tabHome = () => {
  const tab = currentTab();
  if (!tab || tab === 'dashboard') return { to: '/', label: 'Dashboard' };
  return { to: `/${tab}`, label: TABS[tab] };
};
