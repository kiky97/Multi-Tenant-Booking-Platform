// Helpers for showing and entering times in an organization's own time zone.
// The backend stores instants and checks availability in the organization's time zone,
// so the console must not rely on the browser's time zone.

const pad = (value: number): string => String(value).padStart(2, '0');

const partsIn = (instant: number, timeZone: string) => {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hourCycle: 'h23',
  }).formatToParts(new Date(instant));
  const value = (type: Intl.DateTimeFormatPartTypes): number => Number(parts.find((part) => part.type === type)?.value);
  return {
    year: value('year'),
    month: value('month'),
    day: value('day'),
    hour: value('hour'),
    minute: value('minute'),
    second: value('second'),
  };
};

// Milliseconds the zone is ahead of UTC at the given instant.
const offsetAt = (instant: number, timeZone: string): number => {
  const p = partsIn(instant, timeZone);
  const asUtc = Date.UTC(p.year, p.month - 1, p.day, p.hour, p.minute, p.second);
  return asUtc - Math.floor(instant / 1000) * 1000;
};

/**
 * Converts a `datetime-local` value ("YYYY-MM-DDTHH:MM") that means wall-clock time in
 * `timeZone` into an ISO instant. Returns '' for empty or invalid input.
 */
export const zonedLocalToIso = (localDateTime: string, timeZone: string): string => {
  const match = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2}))?$/.exec(localDateTime);
  if (!match) return '';
  const [, y, mo, d, h, mi, s] = match;
  const wallClock = Date.UTC(Number(y), Number(mo) - 1, Number(d), Number(h), Number(mi), Number(s ?? 0));
  let instant = wallClock - offsetAt(wallClock, timeZone);
  // A second pass corrects the guess when the offset differs on either side of a DST change.
  instant = wallClock - offsetAt(instant, timeZone);
  return new Date(instant).toISOString();
};

/** Formats an instant as "YYYY-MM-DD HH:MM" wall-clock time in `timeZone`. */
export const formatInZone = (instant: string, timeZone: string): string => {
  const p = partsIn(new Date(instant).getTime(), timeZone);
  return `${p.year}-${pad(p.month)}-${pad(p.day)} ${pad(p.hour)}:${pad(p.minute)}`;
};

/** Formats an instant as "HH:MM" wall-clock time in `timeZone`. */
export const formatTimeInZone = (instant: string, timeZone: string): string => {
  const p = partsIn(new Date(instant).getTime(), timeZone);
  return `${pad(p.hour)}:${pad(p.minute)}`;
};

export const browserTimeZone = (): string => Intl.DateTimeFormat().resolvedOptions().timeZone;
