import { useCallback, useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { ArrowRight, CheckCheck, RefreshCw, Search, X } from 'lucide-react';
import { emitNotificationsUpdated } from '../components/AppShell';
import { StatusBadge } from '../components/StatusBadge';
import { useToast } from '../components/Toast';
import { ApiError, notificationApi } from '../lib/api';
import { formatCount, formatDateTime, shortUuid } from '../lib/format';
import type {
  NotificationType,
  PageMeta,
  PayrollNotification,
} from '../types/api';

type ReadFilter = 'all' | 'unread';

export function NotificationsPage() {
  const { showToast } = useToast();

  const [items, setItems] = useState<PayrollNotification[]>([]);
  const [pageMeta, setPageMeta] = useState<PageMeta>({
    size: 20,
    number: 0,
    totalElements: 0,
    totalPages: 0,
  });
  const [page, setPage] = useState(0);

  const [readFilter, setReadFilter] = useState<ReadFilter>('all');
  const [typeFilter, setTypeFilter] = useState<NotificationType | ''>('');
  const [searchQuery, setSearchQuery] = useState('');

  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busyAll, setBusyAll] = useState(false);

  const loadNotifications = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await notificationApi.list(page, 20);
      setItems(res.data.content);
      setPageMeta(res.data.page);
    } catch (err) {
      setError(
        err instanceof ApiError ? err.message : 'Failed to load notifications.',
      );
    } finally {
      setLoading(false);
    }
  }, [page]);

  useEffect(() => {
    void loadNotifications();
  }, [loadNotifications]);

  const filteredItems = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return items.filter((n) => {
      if (readFilter === 'unread' && n.read) return false;
      if (typeFilter && n.type !== typeFilter) return false;
      if (!q) return true;
      return (
        n.title.toLowerCase().includes(q) ||
        n.message.toLowerCase().includes(q) ||
        n.jobId.toLowerCase().includes(q)
      );
    });
  }, [items, readFilter, typeFilter, searchQuery]);

  async function handleMarkRead(id: string) {
    setItems((prev) =>
      prev.map((n) => (n.id === id ? { ...n, read: true } : n)),
    );
    try {
      await notificationApi.markRead(id);
      emitNotificationsUpdated();
      showToast('Marked as read');
    } catch (err) {
      setItems((prev) =>
        prev.map((n) => (n.id === id ? { ...n, read: false } : n)),
      );
      const msg =
        err instanceof ApiError ? err.message : 'Could not update status.';
      setError(msg);
      showToast(msg, 'error');
    }
  }

  async function handleMarkAllRead() {
    const previous = items;
    setBusyAll(true);
    setItems((prev) => prev.map((n) => ({ ...n, read: true })));
    try {
      await notificationApi.markAllRead();
      emitNotificationsUpdated();
      showToast('All notifications marked as read');
    } catch (err) {
      setItems(previous);
      const msg =
        err instanceof ApiError ? err.message : 'Could not mark notifications read.';
      setError(msg);
      showToast(msg, 'error');
    } finally {
      setBusyAll(false);
    }
  }

  const hasUnreadOnPage = items.some((n) => !n.read);
  const hasFilters = Boolean(readFilter !== 'all' || typeFilter || searchQuery.trim());

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <h1 className="text-xl font-semibold tracking-tight text-zinc-950">
            Notifications
          </h1>
          <p className="mt-0.5 text-[13px] text-zinc-500">
            Alerts when monthly payroll runs finish or flag employee rows.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => void loadNotifications()}
            disabled={loading}
            className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-white px-3 text-xs font-medium text-zinc-700 shadow-2xs ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50 disabled:opacity-50"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? 'animate-spin' : ''}`} />
            Refresh
          </button>

          <button
            type="button"
            onClick={() => void handleMarkAllRead()}
            disabled={busyAll || !hasUnreadOnPage}
            className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-zinc-900 px-3.5 text-xs font-medium text-white shadow-2xs hover:bg-zinc-800 disabled:cursor-not-allowed disabled:opacity-40"
          >
            <CheckCheck className="h-3.5 w-3.5" />
            Mark all read
          </button>
        </div>
      </div>

      {error ? (
        <div className="rounded-xl bg-rose-50 px-4 py-3 text-xs text-rose-700 ring-1 ring-inset ring-rose-200">
          {error}
        </div>
      ) : null}

      {/* Unified Inbox Sheet */}
      <div className="overflow-hidden rounded-xl bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06]">
        <div className="flex flex-col gap-3 border-b border-zinc-200/80 px-5 py-3 lg:flex-row lg:items-center lg:justify-between">
          <div className="flex items-center gap-1 rounded-lg bg-zinc-100 p-1 w-fit">
            <button
              type="button"
              onClick={() => setReadFilter('all')}
              className={`whitespace-nowrap rounded-md px-3 py-1 text-xs font-medium transition-all ${
                readFilter === 'all'
                  ? 'bg-white text-zinc-950 shadow-2xs'
                  : 'text-zinc-600 hover:text-zinc-900'
              }`}
            >
              All
            </button>
            <button
              type="button"
              onClick={() => setReadFilter('unread')}
              className={`whitespace-nowrap rounded-md px-3 py-1 text-xs font-medium transition-all ${
                readFilter === 'unread'
                  ? 'bg-white text-zinc-950 shadow-2xs'
                  : 'text-zinc-600 hover:text-zinc-900'
              }`}
            >
              Unread
            </button>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <div className="relative">
              <Search className="pointer-events-none absolute top-2.5 left-2.5 h-3.5 w-3.5 text-zinc-400" />
              <input
                type="text"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder="Search alerts..."
                aria-label="Search notifications"
                className="h-8 w-44 rounded-lg border border-zinc-300 bg-white pr-2.5 pl-8 text-xs text-zinc-900 placeholder:text-zinc-400 focus:border-zinc-900 focus:outline-none"
              />
            </div>

            <select
              value={typeFilter}
              onChange={(e) => setTypeFilter(e.target.value as NotificationType | '')}
              aria-label="Filter by outcome"
              className="h-8 rounded-lg border border-zinc-300 bg-white px-2.5 text-xs text-zinc-800 focus:border-zinc-900 focus:outline-none"
            >
              <option value="">All outcomes</option>
              <option value="SUCCESS">Completed</option>
              <option value="WARNING">Needs Review</option>
              <option value="ERROR">Error</option>
            </select>

            {hasFilters ? (
              <button
                type="button"
                onClick={() => {
                  setReadFilter('all');
                  setTypeFilter('');
                  setSearchQuery('');
                }}
                className="inline-flex h-8 items-center gap-1 whitespace-nowrap rounded-lg px-2 text-xs font-medium text-zinc-500 hover:bg-zinc-100 hover:text-zinc-900"
              >
                <X className="h-3.5 w-3.5" />
                Clear
              </button>
            ) : null}
          </div>
        </div>

        {loading && items.length === 0 ? (
          <div className="divide-y divide-zinc-100">
            {Array.from({ length: 4 }).map((_, i) => (
              <div key={i} className="space-y-2 px-5 py-4">
                <div className="h-4 w-56 animate-pulse rounded bg-zinc-200/70" />
                <div className="h-3 w-80 animate-pulse rounded bg-zinc-100" />
              </div>
            ))}
          </div>
        ) : filteredItems.length === 0 ? (
          <div className="px-5 py-14 text-center text-xs text-zinc-500">
            {hasFilters
              ? 'No notifications match your filters.'
              : 'No notifications yet.'}
          </div>
        ) : (
          <ul className="divide-y divide-zinc-100">
            {filteredItems.map((n) => (
              <li
                key={n.id}
                className={`flex flex-col gap-3 px-5 py-4 transition-colors sm:flex-row sm:items-center sm:justify-between ${
                  !n.read ? 'bg-sky-50/25 hover:bg-sky-50/40' : 'hover:bg-zinc-50/80'
                }`}
              >
                <div className="flex min-w-0 items-start gap-3">
                  <span
                    className={`mt-1.5 h-2 w-2 shrink-0 rounded-full ${
                      !n.read ? 'bg-sky-600' : 'bg-transparent'
                    }`}
                  />
                  <div className="min-w-0 space-y-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <StatusBadge status={n.type} />
                      <span className="text-xs font-semibold text-zinc-900">
                        {n.title}
                      </span>
                      <span className="text-[11px] text-zinc-400 tabular-nums">
                        {formatDateTime(n.createdAt)}
                      </span>
                    </div>
                    <p className="text-xs text-zinc-600">{n.message}</p>
                  </div>
                </div>

                <div className="flex shrink-0 items-center gap-2 pl-5 sm:pl-0">
                  {n.jobId ? (
                    <Link
                      to={`/jobs/${n.jobId}`}
                      className="inline-flex items-center gap-1 whitespace-nowrap rounded-md bg-white px-2.5 py-1 text-[11px] font-medium text-zinc-700 ring-1 ring-inset ring-zinc-200 hover:bg-zinc-50"
                    >
                      Open Run <span className="font-mono text-zinc-400">#{shortUuid(n.jobId)}</span>
                      <ArrowRight className="h-3 w-3" />
                    </Link>
                  ) : null}

                  {!n.read ? (
                    <button
                      type="button"
                      onClick={() => void handleMarkRead(n.id)}
                      className="whitespace-nowrap rounded-md bg-zinc-100 px-2.5 py-1 text-[11px] font-medium text-zinc-700 hover:bg-zinc-200"
                    >
                      Mark read
                    </button>
                  ) : null}
                </div>
              </li>
            ))}
          </ul>
        )}

        <div className="flex items-center justify-between border-t border-zinc-200/80 bg-zinc-50/50 px-5 py-3 text-xs text-zinc-500">
          <div className="tabular-nums">
            Page {pageMeta.totalPages === 0 ? 0 : pageMeta.number + 1} of{' '}
            {pageMeta.totalPages} &middot; {formatCount(pageMeta.totalElements)} alerts
          </div>
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              disabled={page <= 0}
              onClick={() => setPage((p) => Math.max(0, p - 1))}
              className="whitespace-nowrap rounded-md bg-white px-2.5 py-1 font-medium text-zinc-700 ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50 disabled:cursor-not-allowed disabled:opacity-40"
            >
              Previous
            </button>
            <button
              type="button"
              disabled={page + 1 >= pageMeta.totalPages}
              onClick={() => setPage((p) => p + 1)}
              className="whitespace-nowrap rounded-md bg-white px-2.5 py-1 font-medium text-zinc-700 ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50 disabled:cursor-not-allowed disabled:opacity-40"
            >
              Next
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
