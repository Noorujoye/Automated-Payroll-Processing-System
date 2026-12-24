import { useCallback, useEffect, useMemo, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import {
  AlertTriangle,
  ArrowRight,
  Ban,
  Check,
  Copy,
  Plus,
  RefreshCw,
  Search,
  X,
} from 'lucide-react';
import { ConfirmModal } from '../components/ConfirmModal';
import { MetricTile } from '../components/MetricTile';
import { resolveJobDisplayStatus, StatusBadge } from '../components/StatusBadge';
import { useToast } from '../components/Toast';
import { useAuth } from '../context/AuthContext';
import { ApiError, payrollApi } from '../lib/api';
import {
  formatCount,
  formatDateTime,
  formatDuration,
  getPayrollMonthWarning,
  shortUuid,
} from '../lib/format';
import type {
  ApprovalStatus,
  JobStatus,
  PageMeta,
  PayrollJob,
} from '../types/api';

const STATUS_TABS: { value: JobStatus | ''; label: string }[] = [
  { value: '', label: 'All' },
  { value: 'PROCESSING', label: 'Processing' },
  { value: 'COMPLETED', label: 'Completed' },
  { value: 'PARTIAL', label: 'Needs Review' },
  { value: 'FAILED', label: 'Failed / Cancelled' },
];

const APPROVAL_OPTIONS: { value: ApprovalStatus; label: string }[] = [
  { value: 'PENDING_APPROVAL', label: 'Needs Approval' },
  { value: 'APPROVED', label: 'Approved' },
  { value: 'VOIDED', label: 'Voided' },
];

const PAGE_SIZES = [10, 25, 50] as const;

function buildPageNumbers(current: number, total: number): (number | 'ellipsis')[] {
  if (total <= 7) {
    return Array.from({ length: total }, (_, i) => i);
  }
  const pages: (number | 'ellipsis')[] = [0];
  if (current > 2) pages.push('ellipsis');
  const start = Math.max(1, current - 1);
  const end = Math.min(total - 2, current + 1);
  for (let i = start; i <= end; i++) pages.push(i);
  if (current < total - 3) pages.push('ellipsis');
  pages.push(total - 1);
  return pages;
}

export function JobsListPage() {
  const { isAdmin } = useAuth();
  const navigate = useNavigate();
  const { showToast } = useToast();

  const [jobs, setJobs] = useState<PayrollJob[]>([]);
  const [pageMeta, setPageMeta] = useState<PageMeta>({
    size: 10,
    number: 0,
    totalElements: 0,
    totalPages: 0,
  });

  const [payrollMonth, setPayrollMonth] = useState('');
  const [status, setStatus] = useState<JobStatus | ''>('');
  const [approvalFilter, setApprovalFilter] = useState<ApprovalStatus | ''>('');
  const [searchQuery, setSearchQuery] = useState('');
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState<number>(10);

  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [cancelTarget, setCancelTarget] = useState<PayrollJob | null>(null);
  const [cancelling, setCancelling] = useState(false);

  const loadJobs = useCallback(
    async (silent = false) => {
      if (!silent) {
        setLoading(true);
        setError(null);
      }
      try {
        const res = await payrollApi.listJobs({
          payrollMonth: payrollMonth.trim() || undefined,
          status,
          page,
          size: pageSize,
        });
        setJobs(res.data.content);
        setPageMeta(res.data.page);
      } catch (err) {
        if (!silent) {
          setError(
            err instanceof ApiError ? err.message : 'Failed to load payroll runs.',
          );
        }
      } finally {
        if (!silent) {
          setLoading(false);
        }
      }
    },
    [payrollMonth, status, page, pageSize],
  );

  useEffect(() => {
    void loadJobs();
  }, [loadJobs]);

  const hasActiveRun = jobs.some(
    (j) => j.status === 'QUEUED' || j.status === 'PROCESSING',
  );

  useEffect(() => {
    if (!hasActiveRun) return;
    const timer = window.setInterval(() => {
      void loadJobs(true);
    }, 4000);
    return () => window.clearInterval(timer);
  }, [hasActiveRun, loadJobs]);

  const filteredJobs = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return jobs.filter((job) => {
      if (approvalFilter && job.approvalStatus !== approvalFilter) {
        return false;
      }
      if (!q) return true;
      return (
        job.jobId.toLowerCase().includes(q) ||
        job.payrollMonth.toLowerCase().includes(q) ||
        (job.createdBy ?? '').toLowerCase().includes(q)
      );
    });
  }, [jobs, approvalFilter, searchQuery]);

  const kpis = useMemo(() => {
    const rowsProcessed = filteredJobs.reduce(
      (sum, j) => sum + (j.processedRows ?? 0),
      0,
    );
    const approvedRuns = filteredJobs.filter(
      (j) => j.approvalStatus === 'APPROVED',
    ).length;
    const pendingApprovals = filteredJobs.filter(
      (j) => j.approvalStatus === 'PENDING_APPROVAL',
    ).length;

    return {
      rowsProcessed,
      approvedRuns,
      pendingApprovals,
    };
  }, [filteredJobs]);

  function handleCopyId(id: string) {
    void navigator.clipboard?.writeText(id);
    setCopiedId(id);
    showToast(`Copied Reference ID ${shortUuid(id)}`);
    window.setTimeout(() => setCopiedId((prev) => (prev === id ? null : prev)), 1500);
  }

  async function handleConfirmCancel() {
    if (!cancelTarget) return;
    setCancelling(true);
    try {
      const res = await payrollApi.cancelJob(cancelTarget.jobId);
      setJobs((prev) =>
        prev.map((j) => (j.jobId === cancelTarget.jobId ? res.data : j)),
      );
      showToast('Payroll run cancelled.');
      setCancelTarget(null);
      void loadJobs(true);
    } catch (err) {
      showToast(
        err instanceof ApiError ? err.message : 'Unable to cancel this run.',
        'error',
      );
    } finally {
      setCancelling(false);
    }
  }

  function clearFilters() {
    setPayrollMonth('');
    setStatus('');
    setApprovalFilter('');
    setSearchQuery('');
    setPage(0);
  }

  const hasFilters = Boolean(
    payrollMonth || status || approvalFilter || searchQuery.trim(),
  );
  const pageNumbers = buildPageNumbers(pageMeta.number, pageMeta.totalPages);
  const rangeStart =
    pageMeta.totalElements === 0 ? 0 : pageMeta.number * pageMeta.size + 1;
  const rangeEnd = Math.min(
    pageMeta.totalElements,
    (pageMeta.number + 1) * pageMeta.size,
  );

  return (
    <div className="space-y-6">
      {/* Header */}
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <h1 className="text-xl font-semibold tracking-tight text-zinc-950">
            Payroll Runs
          </h1>
          <p className="mt-0.5 text-[13px] text-zinc-500">
            Track monthly salary batches, fix flagged employees, and manage approvals.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => void loadJobs()}
            disabled={loading}
            className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-white px-3 text-xs font-medium text-zinc-700 shadow-2xs ring-1 ring-inset ring-zinc-300 transition-colors hover:bg-zinc-50 disabled:opacity-50"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? 'animate-spin' : ''}`} />
            Refresh
          </button>

          {isAdmin ? (
            <Link
              to="/upload"
              className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-zinc-900 px-3.5 text-xs font-medium text-white shadow-2xs transition-colors hover:bg-zinc-800"
            >
              <Plus className="h-3.5 w-3.5" />
              Upload CSV
            </Link>
          ) : null}
        </div>
      </div>

      {/* Unified KPI Strip */}
      <div className="grid grid-cols-2 divide-y divide-zinc-100 overflow-hidden rounded-xl bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06] lg:grid-cols-4 lg:divide-x lg:divide-y-0">
        <MetricTile
          embedded
          label="Total Runs"
          value={formatCount(pageMeta.totalElements)}
          loading={loading && jobs.length === 0}
        />
        <MetricTile
          embedded
          label="Rows Calculated"
          value={formatCount(kpis.rowsProcessed)}
          loading={loading && jobs.length === 0}
        />
        <MetricTile
          embedded
          label="Approved"
          value={formatCount(kpis.approvedRuns)}
          loading={loading && jobs.length === 0}
          tone="emerald"
        />
        <MetricTile
          embedded
          label="Pending Approval"
          value={formatCount(kpis.pendingApprovals)}
          loading={loading && jobs.length === 0}
          tone={kpis.pendingApprovals > 0 ? 'amber' : 'default'}
        />
      </div>

      {error ? (
        <div className="rounded-xl bg-rose-50 px-4 py-3 text-xs text-rose-700 ring-1 ring-inset ring-rose-200">
          {error}
        </div>
      ) : null}

      {/* Unified Table Sheet with Integrated Toolbar */}
      <div className="overflow-hidden rounded-xl bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06]">
        {/* Toolbar */}
        <div className="flex flex-col gap-3 border-b border-zinc-200/80 px-4 py-3 lg:flex-row lg:items-center lg:justify-between">
          {/* Status Segmented Tabs */}
          <div className="flex flex-wrap items-center gap-1 rounded-lg bg-zinc-100 p-1">
            {STATUS_TABS.map((tab) => {
              const active = status === tab.value;
              return (
                <button
                  key={tab.label}
                  type="button"
                  onClick={() => {
                    setStatus(tab.value);
                    setPage(0);
                  }}
                  className={`whitespace-nowrap rounded-md px-2.5 py-1 text-xs font-medium transition-all ${
                    active
                      ? 'bg-white text-zinc-950 shadow-2xs'
                      : 'text-zinc-600 hover:text-zinc-900'
                  }`}
                >
                  {tab.label}
                </button>
              );
            })}
          </div>

          {/* Search & Filters */}
          <div className="flex flex-wrap items-center gap-2">
            <div className="relative">
              <Search className="pointer-events-none absolute top-2.5 left-2.5 h-3.5 w-3.5 text-zinc-400" />
              <input
                type="text"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder="Search ID or uploader..."
                aria-label="Search runs"
                className="h-8 w-44 rounded-lg border border-zinc-300 bg-white pr-2.5 pl-8 text-xs text-zinc-900 placeholder:text-zinc-400 focus:border-zinc-900 focus:outline-none"
              />
            </div>

            <input
              type="month"
              value={payrollMonth}
              onChange={(e) => {
                setPayrollMonth(e.target.value);
                setPage(0);
              }}
              aria-label="Filter by payroll month"
              className="h-8 rounded-lg border border-zinc-300 bg-white px-2.5 font-mono text-xs text-zinc-800 tabular-nums focus:border-zinc-900 focus:outline-none"
            />

            <select
              value={approvalFilter}
              onChange={(e) =>
                setApprovalFilter(e.target.value as ApprovalStatus | '')
              }
              aria-label="Filter by approval status"
              className="h-8 rounded-lg border border-zinc-300 bg-white px-2.5 text-xs text-zinc-800 focus:border-zinc-900 focus:outline-none"
            >
              <option value="">All approvals</option>
              {APPROVAL_OPTIONS.map((opt) => (
                <option key={opt.value} value={opt.value}>
                  {opt.label}
                </option>
              ))}
            </select>

            {hasFilters ? (
              <button
                type="button"
                onClick={clearFilters}
                className="inline-flex h-8 items-center gap-1 whitespace-nowrap rounded-lg px-2 text-xs font-medium text-zinc-500 hover:bg-zinc-100 hover:text-zinc-900"
              >
                <X className="h-3.5 w-3.5" />
                Clear
              </button>
            ) : null}
          </div>
        </div>

        {/* Table */}
        <div className="overflow-x-auto">
          <table className="w-full min-w-[900px] border-collapse text-left text-xs">
            <thead>
              <tr className="border-b border-zinc-200/80 bg-zinc-50/70 text-[11px] font-medium text-zinc-500">
                <th className="px-5 py-2.5">Reference</th>
                <th className="px-4 py-2.5">Pay Month</th>
                <th className="px-4 py-2.5">Status</th>
                <th className="px-4 py-2.5">Approval</th>
                <th className="px-4 py-2.5">Progress</th>
                <th className="px-4 py-2.5 text-right">Duration</th>
                <th className="px-4 py-2.5">Uploaded By</th>
                <th className="px-5 py-2.5 text-right"></th>
              </tr>
            </thead>

            <tbody className="divide-y divide-zinc-100">
              {loading && jobs.length === 0 ? (
                Array.from({ length: 5 }).map((_, idx) => (
                  <tr key={idx}>
                    {Array.from({ length: 8 }).map((__, colIdx) => (
                      <td key={colIdx} className="px-5 py-4">
                        <div className="h-4 w-full max-w-[100px] animate-pulse rounded bg-zinc-200/70" />
                      </td>
                    ))}
                  </tr>
                ))
              ) : filteredJobs.length === 0 ? (
                <tr>
                  <td colSpan={8} className="px-5 py-14 text-center text-xs text-zinc-500">
                    {hasFilters
                      ? 'No payroll runs match your filters.'
                      : 'No payroll runs uploaded yet.'}
                  </td>
                </tr>
              ) : (
                filteredJobs.map((job) => {
                  const pct = Math.min(100, Math.max(0, job.progressPercentage ?? 0));
                  const isActive =
                    job.status === 'QUEUED' || job.status === 'PROCESSING';
                  const unknownTotals = isActive && (job.totalRows ?? 0) === 0;
                  const monthWarning = getPayrollMonthWarning(job.payrollMonth);
                  const canCancelRow = isAdmin && isActive && !job.cancelRequested;

                  return (
                    <tr
                      key={job.jobId}
                      onClick={() =>
                        navigate(`/jobs/${job.jobId}`, {
                          state: { initialJob: job },
                        })
                      }
                      className="group cursor-pointer transition-colors hover:bg-zinc-50/90"
                    >
                      <td className="px-5 py-3.5 font-mono text-zinc-800 whitespace-nowrap">
                        <div className="flex items-center gap-1.5">
                          <span className="font-medium text-zinc-900">
                            {shortUuid(job.jobId)}
                          </span>
                          <button
                            type="button"
                            onClick={(e) => {
                              e.stopPropagation();
                              handleCopyId(job.jobId);
                            }}
                            title="Copy Reference ID"
                            aria-label={`Copy Reference ID ${job.jobId}`}
                            className="rounded p-1 text-zinc-400 opacity-0 transition-opacity group-hover:opacity-100 hover:bg-zinc-200/70 hover:text-zinc-700"
                          >
                            {copiedId === job.jobId ? (
                              <Check className="h-3.5 w-3.5 text-emerald-600" />
                            ) : (
                              <Copy className="h-3.5 w-3.5" />
                            )}
                          </button>
                        </div>
                      </td>

                      <td className="px-4 py-3.5 whitespace-nowrap">
                        <div className="flex items-center gap-1.5">
                          <span className="font-mono font-medium text-zinc-900 tabular-nums">
                            {job.payrollMonth}
                          </span>
                          {monthWarning ? (
                            <span
                              title={monthWarning}
                              aria-label={monthWarning}
                              className="inline-flex items-center text-amber-600"
                            >
                              <AlertTriangle className="h-3.5 w-3.5" />
                            </span>
                          ) : null}
                        </div>
                      </td>

                      <td className="px-4 py-3.5 whitespace-nowrap">
                        <StatusBadge status={resolveJobDisplayStatus(job)} />
                      </td>

                      <td className="px-4 py-3.5 whitespace-nowrap">
                        <StatusBadge status={job.approvalStatus} />
                      </td>

                      <td className="px-4 py-3.5 min-w-[160px] tabular-nums">
                        {unknownTotals ? (
                          <div>
                            <div className="text-[11px] font-medium text-sky-700">
                              Streaming rows...
                            </div>
                            <div className="mt-1.5 h-1.5 w-24 overflow-hidden rounded-full bg-sky-100">
                              <div className="h-full w-1/3 rounded-full bg-sky-600 animate-indeterminate" />
                            </div>
                          </div>
                        ) : (
                          <div>
                            <div className="font-medium text-zinc-900">
                              {formatCount(job.processedRows)}{' '}
                              <span className="font-normal text-zinc-400">
                                / {formatCount(job.totalRows)}
                              </span>
                              {(job.failedCount ?? 0) > 0 ? (
                                <span className="ml-1.5 text-[11px] font-medium text-amber-700">
                                  &middot; {formatCount(job.failedCount)} flagged
                                </span>
                              ) : null}
                            </div>
                            <div className="mt-1.5 h-1 w-24 overflow-hidden rounded-full bg-zinc-100">
                              <div
                                className="h-full rounded-full bg-zinc-800 transition-all"
                                style={{ width: `${pct}%` }}
                              />
                            </div>
                          </div>
                        )}
                      </td>

                      <td className="px-4 py-3.5 text-right whitespace-nowrap text-zinc-600 tabular-nums">
                        {formatDuration(job.durationMs)}
                      </td>

                      <td className="max-w-[180px] px-4 py-3.5">
                        <div className="truncate font-medium text-zinc-800">
                          {job.createdBy ?? '—'}
                        </div>
                        <div className="text-[11px] text-zinc-400 tabular-nums">
                          {formatDateTime(job.createdAt)}
                        </div>
                      </td>

                      <td className="px-5 py-3.5 text-right whitespace-nowrap">
                        <div className="inline-flex items-center gap-1.5">
                          {canCancelRow ? (
                            <button
                              type="button"
                              onClick={(e) => {
                                e.stopPropagation();
                                setCancelTarget(job);
                              }}
                              className="inline-flex items-center gap-1 whitespace-nowrap rounded-md bg-rose-50 px-2.5 py-1 text-[11px] font-medium text-rose-700 ring-1 ring-inset ring-rose-200 hover:bg-rose-100"
                            >
                              <Ban className="h-3 w-3" />
                              Cancel
                            </button>
                          ) : null}

                          <Link
                            to={`/jobs/${job.jobId}`}
                            state={{ initialJob: job }}
                            onClick={(e) => e.stopPropagation()}
                            className="inline-flex items-center gap-1 whitespace-nowrap rounded-md bg-white px-2.5 py-1 text-[11px] font-medium text-zinc-700 ring-1 ring-inset ring-zinc-200 transition-colors hover:bg-zinc-50 hover:text-zinc-950"
                          >
                            View
                            <ArrowRight className="h-3 w-3" />
                          </Link>
                        </div>
                      </td>
                    </tr>
                  );
                })
              )}
            </tbody>
          </table>
        </div>

        {/* Footer */}
        <div className="flex flex-col gap-3 border-t border-zinc-200/80 bg-zinc-50/50 px-5 py-3 text-xs text-zinc-500 sm:flex-row sm:items-center sm:justify-between">
          <div className="flex flex-wrap items-center gap-3">
            <span className="tabular-nums">
              Showing {rangeStart}–{rangeEnd} of {formatCount(pageMeta.totalElements)} runs
            </span>

            <label className="inline-flex items-center gap-1.5">
              <span>Per page</span>
              <select
                value={pageSize}
                onChange={(e) => {
                  setPageSize(Number(e.target.value));
                  setPage(0);
                }}
                aria-label="Rows per page"
                className="rounded-md border border-zinc-300 bg-white px-2 py-1 text-xs font-medium text-zinc-800 tabular-nums focus:border-zinc-900 focus:outline-none"
              >
                {PAGE_SIZES.map((s) => (
                  <option key={s} value={s}>
                    {s}
                  </option>
                ))}
              </select>
            </label>
          </div>

          <div className="flex flex-wrap items-center gap-1">
            <button
              type="button"
              disabled={page <= 0}
              onClick={() => setPage((p) => Math.max(0, p - 1))}
              className="whitespace-nowrap rounded-md bg-white px-2.5 py-1 font-medium text-zinc-700 ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50 disabled:cursor-not-allowed disabled:opacity-40"
            >
              Previous
            </button>

            {pageNumbers.map((item, index) =>
              item === 'ellipsis' ? (
                <span key={`e-${index}`} className="px-1.5 text-zinc-400">
                  ...
                </span>
              ) : (
                <button
                  key={item}
                  type="button"
                  onClick={() => setPage(item)}
                  className={`min-w-[28px] whitespace-nowrap rounded-md px-2 py-1 text-center font-medium tabular-nums ${
                    item === pageMeta.number
                      ? 'bg-zinc-900 text-white'
                      : 'bg-white text-zinc-700 ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50'
                  }`}
                >
                  {item + 1}
                </button>
              ),
            )}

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

      <ConfirmModal
        open={Boolean(cancelTarget)}
        title="Cancel Payroll Run?"
        description={
          cancelTarget
            ? `This stops processing for ${cancelTarget.payrollMonth} (Run ${shortUuid(cancelTarget.jobId)}) and clears partial rows so you can re-upload a corrected CSV right away.`
            : ''
        }
        confirmLabel="Cancel Run"
        tone="danger"
        busy={cancelling}
        onConfirm={() => void handleConfirmCancel()}
        onCancel={() => setCancelTarget(null)}
      />
    </div>
  );
}
