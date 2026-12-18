import { describe, expect, it } from 'vitest';
import { formatInZone, formatTimeInZone, zonedLocalToIso } from '../utils/zonedTime';

describe('zonedLocalToIso', () => {
  it('reads the entered wall-clock time in the organization time zone', () => {
    expect(zonedLocalToIso('2027-01-15T09:00', 'Europe/Zurich')).toBe('2027-01-15T08:00:00.000Z');
    expect(zonedLocalToIso('2027-07-15T09:00', 'Europe/Zurich')).toBe('2027-07-15T07:00:00.000Z');
    expect(zonedLocalToIso('2027-01-15T09:00', 'America/New_York')).toBe('2027-01-15T14:00:00.000Z');
    expect(zonedLocalToIso('2027-01-15T09:00', 'Asia/Shanghai')).toBe('2027-01-15T01:00:00.000Z');
  });

  it('handles days when daylight saving time changes', () => {
    // Europe/Zurich switches to summer time at 02:00 on 2027-03-28.
    expect(zonedLocalToIso('2027-03-28T01:30', 'Europe/Zurich')).toBe('2027-03-28T00:30:00.000Z');
    expect(zonedLocalToIso('2027-03-28T03:30', 'Europe/Zurich')).toBe('2027-03-28T01:30:00.000Z');
  });

  it('returns an empty string for empty or malformed input', () => {
    expect(zonedLocalToIso('', 'Europe/Zurich')).toBe('');
    expect(zonedLocalToIso('tomorrow', 'Europe/Zurich')).toBe('');
  });
});

describe('formatInZone', () => {
  it('shows instants in the organization time zone', () => {
    expect(formatInZone('2027-01-15T08:00:00Z', 'Europe/Zurich')).toBe('2027-01-15 09:00');
    expect(formatTimeInZone('2027-01-15T08:45:00Z', 'Asia/Shanghai')).toBe('16:45');
    expect(formatInZone('2027-01-15T23:30:00Z', 'Asia/Shanghai')).toBe('2027-01-16 07:30');
  });
});
