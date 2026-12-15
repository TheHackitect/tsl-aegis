import { useEffect, useState } from 'react';

const MONTHS_SHORT = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/**
 * Safely parses an ISO-8601 timestamp string from the server (UTC or offset) into a local Date.
 */
export function parseServerDate(iso?: string | null): Date | null {
  if (!iso) return null;
  const trimmed = iso.trim();
  if (!trimmed) return null;
  // If string lacks timezone info, assume UTC
  const hasTz = /[zZ]|[+-]\d{2}:?\d{2}$/.test(trimmed);
  const d = new Date(hasTz ? trimmed : `${trimmed}Z`);
  return Number.isNaN(d.getTime()) ? null : d;
}

/**
 * Formats relative elapsed time: "Just now", "12 seconds ago", "5 minutes ago",
 * "3 hours ago", "2 days ago", "2 weeks ago", "1 month ago".
 */
export function formatRelativeTime(iso?: string | null, nowMs: number = Date.now()): string {
  const d = parseServerDate(iso);
  if (!d) return 'Never';
  const diffSec = Math.max(0, Math.floor((nowMs - d.getTime()) / 1000));
  if (diffSec < 5) return 'Just now';
  if (diffSec < 60) return `${diffSec} ${diffSec === 1 ? 'second' : 'seconds'} ago`;
  const diffMin = Math.floor(diffSec / 60);
  if (diffMin < 60) return `${diffMin} ${diffMin === 1 ? 'minute' : 'minutes'} ago`;
  const diffHr = Math.floor(diffMin / 60);
  if (diffHr < 24) {
    const remMin = diffMin % 60;
    const hrPart = `${diffHr} ${diffHr === 1 ? 'hour' : 'hours'}`;
    return remMin > 0 && diffHr < 6 ? `${hrPart}, ${remMin}m ago` : `${hrPart} ago`;
  }
  const diffDay = Math.floor(diffHr / 24);
  if (diffDay < 7) return `${diffDay} ${diffDay === 1 ? 'day' : 'days'} ago`;
  const diffWeek = Math.floor(diffDay / 7);
  if (diffWeek < 5) return `${diffWeek} ${diffWeek === 1 ? 'week' : 'weeks'} ago`;
  const diffMonth = Math.floor(diffDay / 30);
  if (diffMonth < 12) return `${diffMonth} ${diffMonth === 1 ? 'month' : 'months'} ago`;
  const diffYear = Math.floor(diffDay / 365);
  return `${diffYear} ${diffYear === 1 ? 'year' : 'years'} ago`;
}

/**
 * Formats an exact timestamp reconciled to the ADMIN DEVICE's local timezone:
 * e.g. "15 Dec 2026 at 2:35 AM (GMT)" or "15 Dec 2026 at 4:58 PM (WAT)".
 */
export function formatLocalDateTime(iso?: string | null): string {
  const d = parseServerDate(iso);
  if (!d) return 'Never';
  const day = d.getDate();
  const mon = MONTHS_SHORT[d.getMonth()];
  const year = d.getFullYear();
  let hours = d.getHours();
  const mins = String(d.getMinutes()).padStart(2, '0');
  const ampm = hours >= 12 ? 'PM' : 'AM';
  hours = hours % 12;
  if (hours === 0) hours = 12;

  let tzShort = '';
  try {
    const parts = new Intl.DateTimeFormat(undefined, { timeZoneName: 'short' }).formatToParts(d);
    tzShort = parts.find((p) => p.type === 'timeZoneName')?.value || '';
  } catch {
    tzShort = '';
  }
  if (!tzShort) {
    const offMin = -d.getTimezoneOffset();
    const sign = offMin >= 0 ? '+' : '-';
    const absH = Math.floor(Math.abs(offMin) / 60);
    tzShort = absH === 0 ? 'GMT' : `GMT${sign}${absH}`;
  }
  return `${day} ${mon} ${year} at ${hours}:${mins} ${ampm} (${tzShort})`;
}

export function formatLastSeen(iso?: string | null, nowMs: number = Date.now()): { relative: string; exact: string; combined: string } {
  if (!iso) return { relative: 'Never seen', exact: '—', combined: 'Never seen' };
  const relative = formatRelativeTime(iso, nowMs);
  const exact = formatLocalDateTime(iso);
  return { relative, exact, combined: `${relative} • ${exact}` };
}

/**
 * Lightweight live ticker hook so "X seconds ago" labels update automatically.
 */
export function useNowTick(intervalMs = 5000): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = window.setInterval(() => setNow(Date.now()), intervalMs);
    return () => window.clearInterval(id);
  }, [intervalMs]);
  return now;
}
