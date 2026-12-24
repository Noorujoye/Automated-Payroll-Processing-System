import type { UserRole } from '../types/api';

export function formatMoney(value?: number | null): string {
  const safeValue =
    value === null || value === undefined || Number.isNaN(value) ? 0 : value;
  return new Intl.NumberFormat('en-IN', {
    style: 'currency',
    currency: 'INR',
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  }).format(safeValue);
}

export function formatCount(value?: number | null): string {
  if (value === null || value === undefined) {
    return '0';
  }
  return new Intl.NumberFormat('en-IN').format(value);
}

export function formatDateTime(iso?: string | null): string {
  if (!iso) return '—';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return new Intl.DateTimeFormat('en-IN', {
    dateStyle: 'medium',
    timeStyle: 'short',
  }).format(date);
}

/**
 * Formats durations cleanly:
 * - < 1s -> "747 ms"
 * - 1s..59s -> "12.4 s"
 * - >= 60s -> "16m 52s" (or "1h 4m" if >= 1 hour)
 */
export function formatDuration(ms?: number | null): string {
  if (ms === null || ms === undefined) return '—';
  if (ms < 0) return '0 ms';
  if (ms < 1000) return `${Math.round(ms)} ms`;

  const totalSeconds = Math.floor(ms / 1000);
  if (totalSeconds < 60) {
    return `${(ms / 1000).toFixed(1)} s`;
  }

  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;

  if (hours > 0) {
    return `${hours}h ${minutes}m`;
  }
  return `${minutes}m ${seconds}s`;
}

export function formatPayPeriod(yearMonth?: string | null): string {
  if (!yearMonth) return '—';
  const match = /^(\d{4})-(\d{2})$/.exec(yearMonth.trim());
  if (!match) return yearMonth;
  const year = Number(match[1]);
  const monthIndex = Number(match[2]) - 1;
  if (monthIndex < 0 || monthIndex > 11) return yearMonth;
  const date = new Date(Date.UTC(year, monthIndex, 1));
  return new Intl.DateTimeFormat('en-US', {
    month: 'short',
    year: 'numeric',
    timeZone: 'UTC',
  }).format(date);
}

/**
 * Checks if YYYY-MM falls unusually far in the past (> 12 months back)
 * or in the future (> 1 month ahead) relative to the current month.
 */
export function getPayrollMonthWarning(yearMonth?: string | null): string | null {
  if (!yearMonth) return null;
  const match = /^(\d{4})-(\d{2})$/.exec(yearMonth.trim());
  if (!match) return 'Invalid payroll month format (expected YYYY-MM).';

  const year = Number(match[1]);
  const month = Number(match[2]);
  if (month < 1 || month > 12) return 'Month must be between 01 and 12.';

  const now = new Date();
  const diffMonths = (year - now.getFullYear()) * 12 + (month - (now.getMonth() + 1));

  if (diffMonths > 1) {
    return `Future pay period (${yearMonth} is ${diffMonths} months ahead of the current month).`;
  }
  if (diffMonths < -12) {
    return `Historical pay period (${yearMonth} is more than 12 months in the past).`;
  }
  return null;
}

export function formatRoleLabel(role?: UserRole | string | null): string {
  if (role === 'HR_ADMIN') return 'HR Admin';
  if (role === 'FINANCE_VIEWER') return 'Finance Viewer';
  return role ?? 'User';
}

export function shortUuid(uuid?: string | null): string {
  if (!uuid) return '—';
  return uuid.slice(0, 8);
}
