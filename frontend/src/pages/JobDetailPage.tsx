import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useLocation, useParams } from 'react-router-dom';
import {
  AlertTriangle,
  ArrowLeft,
  Ban,
  Check,
  Copy,
  Download,
  RefreshCw,
  RotateCcw,
  Search,
  ShieldCheck,
  XCircle,
} from 'lucide-react';
import { emitNotificationsUpdated, emitSseStreamState } from '../components/AppShell';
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
  formatMoney,
  formatPayPeriod,
  getPayrollMonthWarning,
  shortUuid,
} from '../lib/format';
import type {
  PayrollJob,
  PayrollJobResults,
  PayrollJobSummary,
} from '../types/api';

type ActiveTab = 'records' | 'errors';
type ConfirmAction = 'approve' | 'void' | 'retry' | 'cancel' | null;

interface LocationState {
  duplicateDetected?: boolean;
  initialJob?: PayrollJob;
}

export function JobDetailPage() {
  const { jobId = '' } = useParams<{ jobId: string }>();
  const location = useLocation();
  const routeState = (location.state as LocationState | null) ?? null;
  const { user, isAdmin } = useAuth();
  const { showToast } = useToast();

  const [job, setJob] = useState<PayrollJob | null>(
    () => routeState?.initialJob ?? null,
  );
  const [summary, setSummary] = useState<PayrollJobSummary | null>(null);
  const [results, setResults] = useState<PayrollJobResults | null>(null);

  const [tab, setTab] = useState<ActiveTab>('records');
  const [searchInput, setSearchInput] = useState('');
  const [debouncedSearch, setDebouncedSearch] = useState('');
  const [resultsPage, setResultsPage] = useState(0);

  const [loadingJob, setLoadingJob] = useState(() => !routeState?.initialJob);
  const [loadingResults, setLoadingResults] = useState(true);
  const [actionBusy, setActionBusy] = useState<string | null>(null);
  const [pendingAction, setPendingAction] = useState<ConfirmAction>(null);
  const [copied, setCopied] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const isFirstSearch = useRef(true);
  useEffect(() => {
    if (isFirstSearch.current) {
      isFirstSearch.current = false;
      return;
    }
    const trimmed = searchInput.trim();
    if (!trimmed) {
      setDebouncedSearch('');
      setResultsPage(0);
      return;
    }
    const timer = window.setTimeout(() => {
      setDebouncedSearch(trimmed);
      setResultsPage(0);
    }, 250);
    return () => window.clearTimeout(timer);
  }, [searchInput]);

  const loadJobMetadata = useCallback(async () => {
    if (!jobId) return;
    setError(null);
    try {
      const [statusResult, summaryResult] = await Promise.allSettled([
        payrollApi.getJobStatus(jobId),
        payrollApi.getJobSummary(jobId),
      ]);

      if (statusResult.status === 'rejected') {
        throw statusResult.reason;
      }

      const freshJob = statusResult.value.data;
      setJob(freshJob);

      const isTerminal =
        freshJob.status !== 'QUEUED' && freshJob.status !== 'PROCESSING';
      if (isTerminal && summaryResult.status === 'fulfilled') {
        setSummary(summaryResult.value.data);
      } else if (!isTerminal) {
        setSummary(null);
      }
    } catch (err) {
      setError(
        err instanceof ApiError ? err.message : 'Unable to load payroll run.',
      );
    } finally {
      setLoadingJob(false);
    }
  }, [jobId]);

  const loadResults = useCallback(async () => {
    if (!jobId) return;
    setLoadingResults(true);
    try {
      const res = await payrollApi.getJobResults(jobId, {
        search: tab === 'records' && debouncedSearch ? debouncedSearch : undefined,
        page: resultsPage,
        size: 25,
      });
      setResults(res.data);
    } catch {
      // Results unavailable while queued
    } finally {
      setLoadingResults(false);
    }
  }, [jobId, tab, debouncedSearch, resultsPage]);

  useEffect(() => {
    void loadJobMetadata();
  }, [loadJobMetadata]);

  useEffect(() => {
    void loadResults();
  }, [loadResults]);

  const isRunning = job?.status === 'QUEUED' || job?.status === 'PROCESSING';

  useEffect(() => {
    if (!jobId || !isRunning) {
      emitSseStreamState(0);
      return;
    }

    emitSseStreamState(1);

    const closeStream = payrollApi.streamJobProgress(
      jobId,
      (snapshot) => {
        setJob((prev) => ({
          ...(prev ?? snapshot),
          ...snapshot,
        }));

        if (snapshot.status !== 'QUEUED' && snapshot.status !== 'PROCESSING') {
          emitSseStreamState(0);
          emitNotificationsUpdated();
          void loadJobMetadata();
          void loadResults();
        }
      },
      () => {
        emitSseStreamState(0);
        void loadJobMetadata();
      },
    );

    return () => {
      emitSseStreamState(0);
      closeStream();
    };
  }, [jobId, isRunning, loadJobMetadata, loadResults]);

  function handleCopyId() {
    if (!job) return;
    void navigator.clipboard?.writeText(job.jobId);
    setCopied(true);
    showToast(`Copied Reference ID ${shortUuid(job.jobId)}`);
    window.setTimeout(() => setCopied(false), 1500);
  }

  async function handleDownload(kind: 'results' | 'errors') {
    if (!job) return;
    setActionBusy(`download-${kind}`);
    setError(null);
    try {
      await payrollApi.downloadCsv(job.jobId, kind);
      showToast(
        kind === 'results'
          ? 'Downloaded payout CSV.'
          : 'Downloaded flagged error rows CSV.',
      );
    } catch (err) {
      const msg =
        err instanceof ApiError ? err.message : 'Download failed.';
      setError(msg);
      showToast(msg, 'error');
    } finally {
      setActionBusy(null);
    }
  }

  async function executeConfirmedAction() {
    if (!job || !pendingAction) return;
    setActionBusy(pendingAction);
    setError(null);
    try {
      if (pendingAction === 'approve') {
        const res = await payrollApi.approveJob(job.jobId);
        setJob(res.data);
        showToast('Payroll run approved.');
      } else if (pendingAction === 'void') {
        const res = await payrollApi.voidJob(job.jobId);
        setJob(res.data);
        setSummary(null);
        void loadResults();
        showToast('Payroll run voided.');
      } else if (pendingAction === 'retry') {
        const res = await payrollApi.retryJob(job.jobId);
        setJob(res.data);
        emitNotificationsUpdated();
        showToast('Payroll run queued to reprocess.', 'info');
      } else if (pendingAction === 'cancel') {
        const res = await payrollApi.cancelJob(job.jobId);
        setJob(res.data);
        setSummary(null);
        void loadResults();
        showToast('Payroll run cancelled.');
      }
      setPendingAction(null);
    } catch (err) {
      const msg =
        err instanceof ApiError ? err.message : 'Action could not be completed.';
      setError(msg);
      showToast(msg, 'error');
    } finally {
      setActionBusy(null);
    }
  }

  const validationStats = useMemo(() => {
    const total = job?.totalRows ?? 0;
    const ok = job?.successCount ?? 0;
    const bad = job?.failedCount ?? 0;
    const passPct = total > 0 ? Math.round((ok / total) * 1000) / 10 : 0;
    return { total, ok, bad, passPct };
  }, [job]);

  if (loadingJob && !job) {
    return (
      <div className="space-y-5">
        <div className="h-4 w-32 animate-pulse rounded bg-zinc-200" />
        <div className="h-24 animate-pulse rounded-xl bg-white ring-1 ring-zinc-950/[0.06]" />
        <div className="grid grid-cols-2 divide-x divide-zinc-100 rounded-xl bg-white ring-1 ring-zinc-950/[0.06] lg:grid-cols-5">
          {Array.from({ length: 5 }).map((_, i) => (
            <MetricTile key={i} embedded label="Loading" value="" loading />
          ))}
        </div>
      </div>
    );
  }

  if (!job) {
    return (
      <div className="space-y-4">
        <Link
          to="/jobs"
          className="inline-flex items-center gap-1.5 whitespace-nowrap text-xs font-medium text-zinc-600 hover:text-zinc-950"
        >
          <ArrowLeft className="h-3.5 w-3.5" />
          Back to Payroll Runs
        </Link>
        <div className="rounded-xl bg-rose-50 px-4 py-3 text-xs text-rose-700 ring-1 ring-inset ring-rose-200">
          {error ?? 'Payroll run not found.'}
        </div>
      </div>
    );
  }

  const isSameMaker = Boolean(
    job.createdBy &&
      user?.email &&
      job.createdBy.toLowerCase() === user.email.toLowerCase(),
  );
  const displayStatus = resolveJobDisplayStatus(job);
  const isCancelled = displayStatus === 'CANCELLED' || displayStatus === 'CANCELLING';
  const canCancel = isAdmin && isRunning && !job.cancelRequested;
  const canRetry =
    isAdmin &&
    !isCancelled &&
    job.approvalStatus === 'PENDING_APPROVAL' &&
    (job.status === 'FAILED' || job.status === 'PARTIAL');
  const canApproveOrVoid =
    isAdmin &&
    !isCancelled &&
    job.approvalStatus === 'PENDING_APPROVAL' &&
    (job.status === 'COMPLETED' || job.status === 'PARTIAL');
  const canExportResults =
    Boolean(job.downloadReady) ||
    job.status === 'COMPLETED' ||
    job.status === 'PARTIAL';
  const hasErrors = (job.failedCount ?? 0) > 0;
  const unknownRunningTotal = isRunning && (job.totalRows ?? 0) === 0;
  const pct = Math.min(100, Math.max(0, job.progressPercentage ?? 0));
  const monthWarning = getPayrollMonthWarning(job.payrollMonth);

  const totalTabPages =
    tab === 'records'
      ? (results?.totalRecordPages ?? 0)
      : (results?.totalErrorPages ?? 0);

  return (
    <div className="space-y-6">
      {/* Header */}
      <div>
        <Link
          to="/jobs"
          className="mb-3 inline-flex items-center gap-1.5 whitespace-nowrap text-xs font-medium text-zinc-500 transition-colors hover:text-zinc-900"
        >
          <ArrowLeft className="h-3.5 w-3.5" />
          Payroll Runs
        </Link>

        <div className="flex flex-col gap-4 lg:flex-row lg:items-start lg:justify-between">
          <div>
            <div className="flex flex-wrap items-center gap-2.5">
              <h1 className="text-xl font-semibold tracking-tight text-zinc-950">
                {formatPayPeriod(job.payrollMonth)} Payroll
              </h1>

              <button
                type="button"
                onClick={handleCopyId}
                title="Copy full Reference ID"
                className="inline-flex items-center gap-1 whitespace-nowrap rounded-md bg-white px-2 py-0.5 font-mono text-[11px] text-zinc-600 ring-1 ring-inset ring-zinc-200 hover:bg-zinc-50"
              >
                #{shortUuid(job.jobId)}
                {copied ? (
                  <Check className="h-3 w-3 text-emerald-600" />
                ) : (
                  <Copy className="h-3 w-3 text-zinc-400" />
                )}
              </button>

              {monthWarning ? (
                <span
                  title={monthWarning}
                  className="inline-flex items-center gap-1 rounded-full bg-amber-50 px-2 py-0.5 text-[11px] font-medium text-amber-800 ring-1 ring-inset ring-amber-200/80"
                >
                  <AlertTriangle className="h-3 w-3" />
                  Out-of-range period
                </span>
              ) : null}

              <StatusBadge status={displayStatus} />
              <StatusBadge status={job.approvalStatus} />
            </div>

            <p className="mt-1 text-xs text-zinc-500">
              Pay month <span className="font-mono text-zinc-700">{job.payrollMonth}</span> &middot; Reference{' '}
              <span className="font-mono text-zinc-600">{job.jobId}</span>
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={() => {
                void loadJobMetadata();
                void loadResults();
              }}
              className="inline-flex h-8 items-center gap-1.5 whitespace-nowrap rounded-lg bg-white px-3 text-xs font-medium text-zinc-700 shadow-2xs ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50"
            >
              <RefreshCw className="h-3.5 w-3.5" />
              Refresh
            </button>

            {canCancel ? (
              <button
                type="button"
                onClick={() => setPendingAction('cancel')}
                disabled={actionBusy !== null}
                className="inline-flex h-8 items-center gap-1.5 whitespace-nowrap rounded-lg bg-rose-50 px-3 text-xs font-medium text-rose-700 ring-1 ring-inset ring-rose-200 hover:bg-rose-100 disabled:opacity-50"
              >
                <Ban className="h-3.5 w-3.5" />
                Cancel Run
              </button>
            ) : null}

            {canExportResults ? (
              <button
                type="button"
                onClick={() => void handleDownload('results')}
                disabled={actionBusy !== null}
                className="inline-flex h-8 items-center gap-1.5 whitespace-nowrap rounded-lg bg-white px-3 text-xs font-medium text-zinc-700 shadow-2xs ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50 disabled:opacity-50"
              >
                <Download className="h-3.5 w-3.5" />
                Export Payout CSV
              </button>
            ) : null}

            {hasErrors ? (
              <button
                type="button"
                onClick={() => void handleDownload('errors')}
                disabled={actionBusy !== null}
                className="inline-flex h-8 items-center gap-1.5 whitespace-nowrap rounded-lg bg-rose-50 px-3 text-xs font-medium text-rose-700 ring-1 ring-inset ring-rose-200 hover:bg-rose-100 disabled:opacity-50"
              >
                <Download className="h-3.5 w-3.5" />
                Export Errors CSV
              </button>
            ) : null}

            {canRetry ? (
              <button
                type="button"
                onClick={() => setPendingAction('retry')}
                disabled={actionBusy !== null}
                className="inline-flex h-8 items-center gap-1.5 whitespace-nowrap rounded-lg bg-white px-3 text-xs font-medium text-zinc-800 shadow-2xs ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50 disabled:opacity-50"
              >
                <RotateCcw className="h-3.5 w-3.5" />
                Retry Run
              </button>
            ) : null}

            {canApproveOrVoid ? (
              <>
                <button
                  type="button"
                  onClick={() => setPendingAction('void')}
                  disabled={actionBusy !== null}
                  className="inline-flex h-8 items-center gap-1.5 whitespace-nowrap rounded-lg bg-white px-3 text-xs font-medium text-rose-700 shadow-2xs ring-1 ring-inset ring-rose-200 hover:bg-rose-50 disabled:opacity-50"
                >
                  <XCircle className="h-3.5 w-3.5" />
                  Void
                </button>

                <button
                  type="button"
                  onClick={() => setPendingAction('approve')}
                  disabled={actionBusy !== null || isSameMaker}
                  title={
                    isSameMaker
                      ? 'A different HR Admin must approve a batch you uploaded'
                      : 'Approve payroll run'
                  }
                  className="inline-flex h-8 items-center gap-1.5 whitespace-nowrap rounded-lg bg-zinc-900 px-3.5 text-xs font-medium text-white shadow-2xs hover:bg-zinc-800 disabled:cursor-not-allowed disabled:opacity-40"
                >
                  <ShieldCheck className="h-3.5 w-3.5" />
                  Approve Run
                </button>
              </>
            ) : null}
          </div>
        </div>
      </div>

      {/* Notices */}
      {routeState?.duplicateDetected || job.duplicate ? (
        <div className="rounded-xl bg-sky-50/80 px-4 py-3 text-xs text-sky-900 ring-1 ring-inset ring-sky-200">
          Duplicate sheet detected: this exact file was already processed for{' '}
          <span className="font-mono font-semibold">{job.payrollMonth}</span>. Showing the existing run so employees aren&apos;t paid twice.
        </div>
      ) : null}

      {canApproveOrVoid && isSameMaker ? (
        <div className="rounded-xl bg-amber-50/80 px-4 py-3 text-xs text-amber-900 ring-1 ring-inset ring-amber-200">
          Two-person sign-off active: because you uploaded this file (<span className="font-mono">{job.createdBy}</span>), a second HR Admin needs to approve it (<Link to="/team" className="font-semibold underline underline-offset-2">Team Access</Link>).
        </div>
      ) : !isAdmin && job.approvalStatus === 'PENDING_APPROVAL' && !isCancelled ? (
        <div className="rounded-xl bg-white px-4 py-3 text-xs text-zinc-600 ring-1 ring-zinc-950/[0.06]">
          Read-only view: an HR Admin needs to approve this run before payout.
        </div>
      ) : null}

      {error ? (
        <div className="rounded-xl bg-rose-50 px-4 py-3 text-xs text-rose-700 ring-1 ring-inset ring-rose-200">
          {error}
        </div>
      ) : null}

      {job.errorSummary && (job.status === 'FAILED' || isCancelled) ? (
        <div
          className={`rounded-xl px-4 py-3 text-xs ring-1 ring-inset ${
            isCancelled
              ? 'bg-zinc-100/80 text-zinc-700 ring-zinc-200'
              : 'bg-rose-50 text-rose-800 ring-rose-200'
          }`}
        >
          <span className="font-semibold">Status Note:</span> {job.errorSummary}
        </div>
      ) : null}

      {/* Unified Payout Summary Strip */}
      {summary && !isCancelled ? (
        <div className="grid grid-cols-2 divide-y divide-zinc-100 overflow-hidden rounded-xl bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06] sm:grid-cols-3 lg:grid-cols-5 lg:divide-x lg:divide-y-0">
          <MetricTile
            embedded
            label="Employees Paid"
            value={formatCount(summary.processedEmployees)}
          />
          <MetricTile
            embedded
            label="Base Salary"
            value={formatMoney(summary.totalBaseSalary)}
          />
          <MetricTile
            embedded
            label="Bonus Paid"
            value={formatMoney(summary.totalBonusPaid)}
          />
          <MetricTile
            embedded
            label="Total Net Payout"
            value={formatMoney(summary.totalNetPayout)}
            tone="emerald"
          />
          <MetricTile
            embedded
            label="Average Net Pay"
            value={formatMoney(summary.averageNetSalary)}
          />
        </div>
      ) : !isRunning && job.status !== 'FAILED' && !isCancelled ? (
        <div className="grid grid-cols-2 divide-y divide-zinc-100 overflow-hidden rounded-xl bg-white ring-1 ring-zinc-950/[0.06] sm:grid-cols-3 lg:grid-cols-5 lg:divide-x lg:divide-y-0">
          {[
            'Employees Paid',
            'Base Salary',
            'Bonus Paid',
            'Total Net Payout',
            'Average Net Pay',
          ].map((label) => (
            <MetricTile key={label} embedded label={label} value="" loading />
          ))}
        </div>
      ) : null}

      {/* Run Details & Row Check Breakdown */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-12">
        <div className="rounded-xl bg-white p-5 shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06] lg:col-span-7">
          <div className="flex items-center justify-between">
            <h2 className="text-xs font-semibold text-zinc-950">
              {isRunning ? 'Calculation Progress' : 'Run Summary'}
            </h2>
            <span className="font-mono text-xs font-semibold text-zinc-700 tabular-nums">
              {unknownRunningTotal
                ? 'Streaming rows...'
                : `${pct}% (${formatCount(job.processedRows)} / ${formatCount(job.totalRows)} rows)`}
            </span>
          </div>

          <div className="mt-3 h-1.5 w-full overflow-hidden rounded-full bg-zinc-100">
            {unknownRunningTotal ? (
              <div className="h-full w-1/3 rounded-full bg-sky-600 animate-indeterminate" />
            ) : (
              <div
                className="h-full rounded-full bg-zinc-900 transition-all duration-300"
                style={{ width: `${pct}%` }}
              />
            )}
          </div>

          <dl className="mt-5 grid grid-cols-2 gap-x-6 gap-y-4 border-t border-zinc-100 pt-4 text-xs sm:grid-cols-4">
            <div>
              <dt className="text-zinc-500">Uploaded By</dt>
              <dd className="mt-0.5 truncate font-medium text-zinc-900">
                {job.createdBy ?? '—'}
              </dd>
            </div>
            <div>
              <dt className="text-zinc-500">Duration</dt>
              <dd className="mt-0.5 font-medium text-zinc-900 tabular-nums">
                {formatDuration(job.durationMs)}
              </dd>
            </div>
            <div>
              <dt className="text-zinc-500">Created</dt>
              <dd className="mt-0.5 font-medium text-zinc-800 tabular-nums">
                {formatDateTime(job.createdAt)}
              </dd>
            </div>
            <div>
              <dt className="text-zinc-500">
                {job.approvedBy ? 'Approved By' : job.voidedBy ? 'Voided / Cancelled' : 'Approver'}
              </dt>
              <dd className="mt-0.5 truncate font-medium text-zinc-900">
                {job.approvedBy ?? job.voidedBy ?? 'Awaiting sign-off'}
              </dd>
            </div>
          </dl>
        </div>

        {/* Row Check Card */}
        <div className="flex flex-col justify-between rounded-xl bg-white p-5 shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06] lg:col-span-5">
          <div>
            <div className="flex items-center justify-between">
              <h2 className="text-xs font-semibold text-zinc-950">Row Check</h2>
              <span className="font-mono text-xs font-semibold text-zinc-700 tabular-nums">
                {validationStats.total > 0 ? `${validationStats.passPct}% valid` : '—'}
              </span>
            </div>

            <div className="mt-3 flex h-1.5 w-full overflow-hidden rounded-full bg-zinc-100">
              {validationStats.total > 0 ? (
                <>
                  <div
                    className="h-full bg-emerald-500 transition-all"
                    style={{
                      width: `${(validationStats.ok / validationStats.total) * 100}%`,
                    }}
                  />
                  <div
                    className="h-full bg-rose-500 transition-all"
                    style={{
                      width: `${(validationStats.bad / validationStats.total) * 100}%`,
                    }}
                  />
                </>
              ) : null}
            </div>

            <div className="mt-4 grid grid-cols-3 divide-x divide-zinc-100 rounded-lg bg-zinc-50/70 py-2.5 text-center text-xs ring-1 ring-inset ring-zinc-200/70 tabular-nums">
              <div>
                <div className="text-[11px] text-zinc-500">Total</div>
                <div className="mt-0.5 font-semibold text-zinc-900">
                  {formatCount(validationStats.total)}
                </div>
              </div>
              <div>
                <div className="text-[11px] text-emerald-700">Valid</div>
                <div className="mt-0.5 font-semibold text-emerald-700">
                  {formatCount(validationStats.ok)}
                </div>
              </div>
              <div>
                <div className="text-[11px] text-rose-700">Flagged</div>
                <div className="mt-0.5 font-semibold text-rose-700">
                  {formatCount(validationStats.bad)}
                </div>
              </div>
            </div>
          </div>

          <div className="mt-4 border-t border-zinc-100 pt-2.5 text-[11px] text-zinc-400 tabular-nums">
            Finished {formatDateTime(job.completedAt)}
          </div>
        </div>
      </div>

      {/* Unified Payouts & Errors Sheet */}
      <div className="overflow-hidden rounded-xl bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06]">
        <div className="flex flex-col gap-3 border-b border-zinc-200/80 px-5 sm:flex-row sm:items-center sm:justify-between">
          <div className="flex items-center gap-6">
            <button
              type="button"
              onClick={() => {
                setTab('records');
                setResultsPage(0);
              }}
              className={`border-b-2 py-3.5 text-xs font-semibold whitespace-nowrap transition-colors ${
                tab === 'records'
                  ? 'border-zinc-900 text-zinc-950'
                  : 'border-transparent text-zinc-500 hover:text-zinc-800'
              }`}
            >
              Employee Payouts{' '}
              <span className="ml-1 rounded-full bg-zinc-100 px-2 py-0.5 text-[11px] font-medium text-zinc-600 tabular-nums">
                {formatCount(job.successCount)}
              </span>
            </button>

            <button
              type="button"
              onClick={() => {
                setTab('errors');
                setResultsPage(0);
              }}
              className={`border-b-2 py-3.5 text-xs font-semibold whitespace-nowrap transition-colors ${
                tab === 'errors'
                  ? 'border-zinc-900 text-zinc-950'
                  : 'border-transparent text-zinc-500 hover:text-zinc-800'
              }`}
            >
              Flagged Rows{' '}
              <span
                className={`ml-1 rounded-full px-2 py-0.5 text-[11px] font-medium tabular-nums ${
                  hasErrors
                    ? 'bg-amber-50 text-amber-800'
                    : 'bg-zinc-100 text-zinc-600'
                }`}
              >
                {formatCount(job.failedCount)}
              </span>
            </button>
          </div>

          {tab === 'records' ? (
            <div className="relative py-2.5 sm:py-0 sm:w-64">
              <Search className="pointer-events-none absolute top-4.5 sm:top-2 left-2.5 h-3.5 w-3.5 text-zinc-400" />
              <input
                type="text"
                value={searchInput}
                onChange={(e) => setSearchInput(e.target.value)}
                placeholder="Search employee ID or name..."
                className="h-8 w-full rounded-lg border border-zinc-300 bg-white pr-3 pl-8 text-xs text-zinc-900 placeholder:text-zinc-400 focus:border-zinc-900 focus:outline-none"
              />
            </div>
          ) : null}
        </div>

        <div className="overflow-x-auto">
          {tab === 'records' ? (
            <table className="w-full min-w-[780px] border-collapse text-left text-xs">
              <thead>
                <tr className="border-b border-zinc-200/80 bg-zinc-50/70 text-[11px] font-medium text-zinc-500">
                  <th className="px-5 py-2.5">Employee ID</th>
                  <th className="px-4 py-2.5">Employee Name</th>
                  <th className="px-4 py-2.5">Pay Month</th>
                  <th className="px-4 py-2.5 text-right">Monthly Salary</th>
                  <th className="px-4 py-2.5 text-right">Attendance</th>
                  <th className="px-4 py-2.5 text-right">Bonus</th>
                  <th className="px-5 py-2.5 text-right">Net Payout</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-zinc-100">
                {loadingResults && !results ? (
                  Array.from({ length: 4 }).map((_, idx) => (
                    <tr key={idx}>
                      {Array.from({ length: 7 }).map((__, colIdx) => (
                        <td key={colIdx} className="px-5 py-3.5">
                          <div className="h-4 w-full max-w-[90px] animate-pulse rounded bg-zinc-200/70" />
                        </td>
                      ))}
                    </tr>
                  ))
                ) : !results || results.records.length === 0 ? (
                  <tr>
                    <td colSpan={7} className="px-5 py-12 text-center text-zinc-500">
                      {debouncedSearch
                        ? 'No employees match that search query.'
                        : 'No calculated payouts available for this run.'}
                    </td>
                  </tr>
                ) : (
                  results.records.map((rec) => (
                    <tr
                      key={`${rec.employeeId}-${rec.payrollMonth}`}
                      className="transition-colors hover:bg-zinc-50/80"
                    >
                      <td className="px-5 py-3 font-mono text-zinc-700 whitespace-nowrap">
                        {rec.employeeId}
                      </td>
                      <td className="px-4 py-3 font-medium text-zinc-900">
                        {rec.name}
                      </td>
                      <td className="px-4 py-3 font-mono text-zinc-500 tabular-nums whitespace-nowrap">
                        {rec.payrollMonth}
                      </td>
                      <td className="px-4 py-3 text-right text-zinc-700 tabular-nums whitespace-nowrap">
                        {formatMoney(rec.monthlySalary)}
                      </td>
                      <td className="px-4 py-3 text-right text-zinc-500 tabular-nums whitespace-nowrap">
                        {rec.presentDays} / {rec.workingDays}
                      </td>
                      <td className="px-4 py-3 text-right text-zinc-700 tabular-nums whitespace-nowrap">
                        {formatMoney(rec.bonus)}
                      </td>
                      <td className="px-5 py-3 text-right font-semibold text-zinc-950 tabular-nums whitespace-nowrap">
                        {formatMoney(rec.netSalary)}
                      </td>
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          ) : (
            <table className="w-full min-w-[780px] border-collapse text-left text-xs">
              <thead>
                <tr className="border-b border-zinc-200/80 bg-zinc-50/70 text-[11px] font-medium text-zinc-500">
                  <th className="px-5 py-2.5">Row</th>
                  <th className="px-4 py-2.5">Employee ID</th>
                  <th className="px-4 py-2.5">Issue</th>
                  <th className="px-4 py-2.5">Reason</th>
                  <th className="px-5 py-2.5">Uploaded Row Text</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-zinc-100">
                {loadingResults && !results ? (
                  Array.from({ length: 4 }).map((_, idx) => (
                    <tr key={idx}>
                      {Array.from({ length: 5 }).map((__, colIdx) => (
                        <td key={colIdx} className="px-5 py-3.5">
                          <div className="h-4 w-full max-w-[110px] animate-pulse rounded bg-zinc-200/70" />
                        </td>
                      ))}
                    </tr>
                  ))
                ) : !results || results.errors.length === 0 ? (
                  <tr>
                    <td colSpan={5} className="px-5 py-12 text-center text-zinc-500">
                      No errors found in this payroll run.
                    </td>
                  </tr>
                ) : (
                  results.errors.map((errRow) => (
                    <tr
                      key={`${errRow.rowNumber}-${errRow.errorCode ?? 'err'}`}
                      className="transition-colors hover:bg-zinc-50/80"
                    >
                      <td className="px-5 py-3 font-mono text-zinc-600 tabular-nums whitespace-nowrap">
                        #{errRow.rowNumber}
                      </td>
                      <td className="px-4 py-3 font-mono text-zinc-800 whitespace-nowrap">
                        {errRow.employeeId ?? '—'}
                      </td>
                      <td className="px-4 py-3 whitespace-nowrap">
                        <span className="rounded-full bg-rose-50 px-2 py-0.5 font-mono text-[10px] font-medium text-rose-700 ring-1 ring-inset ring-rose-200/80">
                          {errRow.errorCode ?? 'INVALID_ROW'}
                        </span>
                      </td>
                      <td className="px-4 py-3 text-zinc-700">
                        {errRow.errorMessage}
                      </td>
                      <td className="max-w-xs truncate px-5 py-3 font-mono text-[11px] text-zinc-500">
                        {errRow.rawRowData}
                      </td>
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          )}
        </div>

        <div className="flex items-center justify-between border-t border-zinc-200/80 bg-zinc-50/50 px-5 py-3 text-xs text-zinc-500">
          <div className="tabular-nums">
            Page {totalTabPages === 0 ? 0 : resultsPage + 1} of {totalTabPages}
          </div>
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              disabled={resultsPage <= 0}
              onClick={() => setResultsPage((p) => Math.max(0, p - 1))}
              className="whitespace-nowrap rounded-md bg-white px-2.5 py-1 font-medium text-zinc-700 ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50 disabled:cursor-not-allowed disabled:opacity-40"
            >
              Previous
            </button>
            <button
              type="button"
              disabled={resultsPage + 1 >= totalTabPages}
              onClick={() => setResultsPage((p) => p + 1)}
              className="whitespace-nowrap rounded-md bg-white px-2.5 py-1 font-medium text-zinc-700 ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50 disabled:cursor-not-allowed disabled:opacity-40"
            >
              Next
            </button>
          </div>
        </div>
      </div>

      {/* Modals */}
      <ConfirmModal
        open={pendingAction === 'cancel'}
        title="Cancel Active Payroll Run?"
        description={`This stops processing for ${job.payrollMonth} and removes partial rows so you can upload a corrected CSV right away.`}
        confirmLabel="Cancel Run"
        tone="danger"
        busy={actionBusy === 'cancel'}
        onConfirm={() => void executeConfirmedAction()}
        onCancel={() => setPendingAction(null)}
      />

      <ConfirmModal
        open={pendingAction === 'approve'}
        title="Approve Payroll Run?"
        description={`You are approving ${formatCount(job.successCount)} employee payouts for ${job.payrollMonth}. Approved runs cannot be voided later.`}
        confirmLabel="Approve Run"
        busy={actionBusy === 'approve'}
        onConfirm={() => void executeConfirmedAction()}
        onCancel={() => setPendingAction(null)}
      />

      <ConfirmModal
        open={pendingAction === 'void'}
        title="Void Run & Clear Payouts?"
        description={`Voiding this run permanently removes calculated rows for ${job.payrollMonth} so you can upload a corrected CSV file.`}
        confirmLabel="Void Run"
        tone="danger"
        busy={actionBusy === 'void'}
        onConfirm={() => void executeConfirmedAction()}
        onCancel={() => setPendingAction(null)}
      />

      <ConfirmModal
        open={pendingAction === 'retry'}
        title="Retry Failed Payroll Run?"
        description={`Retries processing the uploaded CSV file for ${job.payrollMonth}.`}
        confirmLabel="Retry Run"
        busy={actionBusy === 'retry'}
        onConfirm={() => void executeConfirmedAction()}
        onCancel={() => setPendingAction(null)}
      />
    </div>
  );
}
