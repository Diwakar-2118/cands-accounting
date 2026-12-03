import { describe, expect, it } from 'vitest';
import { barWidth, groupDigits, humanize, statusTone } from './format';

describe('format', () => {
  it('groups digits without touching decimals', () => {
    expect(groupDigits('105312373.82')).toBe('105,312,373.82');
    expect(groupDigits('-6654.00')).toBe('-6,654.00');
    expect(groupDigits('105244131.53 DR')).toBe('105,244,131.53 DR');
    expect(groupDigits(null)).toBe('—');
  });

  it('humanizes keys', () => {
    expect(humanize('totalTransactions')).toBe('Total transactions');
    expect(humanize('OUTGOING_FILE_DATA')).toBe('Outgoing file data');
  });

  it('maps statuses to tones, unknown is never good', () => {
    expect(statusTone('SUCCESS')).toBe('good');
    expect(statusTone('INCOMPLETE')).toBe('muted');
    expect(statusTone('NOT_CONFIGURED')).toBe('muted');
    expect(statusTone('FAILED')).toBe('bad');
  });

  it('bar width is bounded and safe', () => {
    expect(barWidth(5, 10)).toBe('50.0%');
    expect(barWidth(5, 0)).toBe('0%');
    expect(barWidth(20, 10)).toBe('100.0%');
  });
});
