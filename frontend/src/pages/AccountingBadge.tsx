import { groupDigits } from '../format';

export type AccountingEntry = {
  description: string | null;
  side: string | null;
  line: string | null;
  amount: string | null;
  currency: string | null;
  postedAt: string | null;
  collection: string;
};

/** "In accounting" (green) / "Not in accounting" (purple) / "Checking…" for one C&S transaction. */
export function AccountingBadge({ mark, entries }: { mark?: string; entries?: AccountingEntry[] | null }) {
  const list = entries ?? [];
  if (mark === 'IN') {
    const tip = list.map((e) => `${e.description} · ${e.side} ${e.currency ?? ''} ${groupDigits(e.amount ?? '')} (${e.collection})`).join('\n');
    return <span className="badge good" title={tip}>✓ In accounting</span>;
  }
  if (mark === 'NOT_IN') return <span className="badge acc" title="No accounting entry has this transaction's RRN">Not in accounting</span>;
  if (mark === 'CHECKING') return <span className="badge muted" title="Will be searched in accounting at the next check (every 3 minutes)">Checking…</span>;
  return <span className="muted">—</span>;
}

/** The accounting entries of a transaction, one line each: description, DR/CR, amount. */
export function AccountingEntries({ entries }: { entries?: AccountingEntry[] | null }) {
  const list = entries ?? [];
  if (list.length === 0) return null;
  return (
    <div className="acc-entries">
      {list.map((e, i) => (
        <div key={i}>
          {e.description} <b>{e.side === 'DEBIT' ? 'DR' : e.side === 'CREDIT' ? 'CR' : e.side}</b>{' '}
          {e.amount ? `${e.currency ?? ''} ${groupDigits(e.amount)}` : ''}
        </div>
      ))}
    </div>
  );
}
