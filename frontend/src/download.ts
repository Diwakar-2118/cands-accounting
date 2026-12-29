/** Save rows as a CSV file (UTF-8 with BOM so Excel shows ₹ and names correctly). */
export function downloadCsv(name: string, header: string[], rows: (string | number | null | undefined)[][]) {
  const cell = (v: string | number | null | undefined) => {
    const s = v == null ? '' : String(v);
    return /[",\r\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
  };
  const text = [header, ...rows].map((r) => r.map(cell).join(',')).join('\r\n');
  const url = URL.createObjectURL(new Blob(['\ufeff' + text], { type: 'text/csv;charset=utf-8' }));
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/** Problems found by a file's checks, for the CSV "Check details" column. */
export const checkNotes = (checks: { ok: boolean; detail: string; info?: boolean }[] = []) =>
  checks.filter((c) => !c.ok || c.info).map((c) => c.detail).join(' | ');
