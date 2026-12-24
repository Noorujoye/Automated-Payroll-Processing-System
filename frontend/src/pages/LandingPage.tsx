import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import {
  ArrowRight,
  CheckCircle2,
  ChevronRight,
  FileSpreadsheet,
  Upload,
} from 'lucide-react';
import { BrandMark } from '../components/BrandMark';
import { MetricTile } from '../components/MetricTile';
import { resolveJobDisplayStatus, StatusBadge } from '../components/StatusBadge';
import { useAuth } from '../context/AuthContext';
import { payrollApi } from '../lib/api';
import {
  formatCount,
  formatDateTime,
  formatPayPeriod,
  shortUuid,
} from '../lib/format';
import type { PayrollJob } from '../types/api';

export function LandingPage({ isStandalone = false }: { isStandalone?: boolean }) {
  const { user, isAdmin } = useAuth();
  const navigate = useNavigate();

  const [recentJobs, setRecentJobs] = useState<PayrollJob[]>([]);
  const [totalRuns, setTotalRuns] = useState<number>(0);
  const [loading, setLoading] = useState(Boolean(user));

  useEffect(() => {
    if (!user) {
      setLoading(false);
      return;
    }
    let cancelled = false;
    setLoading(true);
    payrollApi
      .listJobs({ page: 0, size: 25 })
      .then((res) => {
        if (cancelled) return;
        setRecentJobs(res.data.content);
        setTotalRuns(res.data.page.totalElements);
      })
      .catch(() => {
        // Silently leave empty when backend unreachable
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [user]);

  const employeesPaid = recentJobs.reduce(
    (sum, j) => sum + (j.successCount ?? 0),
    0,
  );
  const pendingApproval = recentJobs.filter(
    (j) =>
      j.approvalStatus === 'PENDING_APPROVAL' &&
      (j.status === 'COMPLETED' || j.status === 'PARTIAL'),
  );
  const approvedCount = recentJobs.filter(
    (j) => j.approvalStatus === 'APPROVED',
  ).length;
  const attentionRuns = recentJobs.filter(
    (j) =>
      j.status === 'PARTIAL' ||
      (j.approvalStatus === 'PENDING_APPROVAL' && j.status === 'COMPLETED'),
  );

  function handleLaunchConsole() {
    navigate(user ? '/jobs' : '/login');
  }

  function handleUploadSample() {
    if (user && isAdmin) {
      navigate('/upload?sample=1');
    } else if (user) {
      navigate('/jobs');
    } else {
      navigate('/login?next=/upload?sample=1');
    }
  }

  // Signed-in workspace Overview (clean SaaS dashboard, zero marketing fluff)
  if (!isStandalone && user) {
    const firstName = user.fullName.trim().split(/\s+/)[0] || 'there';

    return (
      <div className="space-y-6">
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div>
            <h1 className="text-xl font-semibold tracking-tight text-zinc-950">
              Welcome back, {firstName}
            </h1>
            <p className="mt-0.5 text-[13px] text-zinc-500">
              Overview of recent monthly pay runs and batches awaiting review.
            </p>
          </div>

          <div className="flex items-center gap-2.5">
            {isAdmin ? (
              <>
                <button
                  type="button"
                  onClick={handleUploadSample}
                  className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-white px-3.5 text-xs font-medium text-zinc-700 shadow-2xs ring-1 ring-inset ring-zinc-300 transition-colors hover:bg-zinc-50"
                >
                  Try Sample CSV
                </button>
                <Link
                  to="/upload"
                  className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-zinc-900 px-3.5 text-xs font-medium text-white shadow-2xs transition-colors hover:bg-zinc-800"
                >
                  <Upload className="h-3.5 w-3.5" />
                  Upload CSV
                </Link>
              </>
            ) : (
              <Link
                to="/jobs"
                className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-zinc-900 px-3.5 text-xs font-medium text-white shadow-2xs transition-colors hover:bg-zinc-800"
              >
                View All Runs
                <ArrowRight className="h-3.5 w-3.5" />
              </Link>
            )}
          </div>
        </div>

        {/* Unified 4-KPI strip */}
        <div className="grid grid-cols-2 divide-y divide-zinc-100 overflow-hidden rounded-xl bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06] lg:grid-cols-4 lg:divide-x lg:divide-y-0">
          <MetricTile
            embedded
            label="Total Payroll Runs"
            value={formatCount(totalRuns)}
            loading={loading}
          />
          <MetricTile
            embedded
            label="Employees Calculated"
            value={formatCount(employeesPaid)}
            loading={loading}
          />
          <MetricTile
            embedded
            label="Awaiting Approval"
            value={formatCount(pendingApproval.length)}
            loading={loading}
            tone={pendingApproval.length > 0 ? 'amber' : 'default'}
          />
          <MetricTile
            embedded
            label="Approved Runs"
            value={formatCount(approvedCount)}
            loading={loading}
            tone="emerald"
          />
        </div>

        {/* Two-column activity layout */}
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
          {/* Recent Runs List */}
          <div className="overflow-hidden rounded-xl bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06] lg:col-span-8">
            <div className="flex items-center justify-between border-b border-zinc-100 px-5 py-3.5">
              <h2 className="text-sm font-semibold text-zinc-950">
                Recent Payroll Runs
              </h2>
              <Link
                to="/jobs"
                className="text-xs font-medium text-zinc-600 hover:text-zinc-950"
              >
                View all &rarr;
              </Link>
            </div>

            {loading ? (
              <div className="divide-y divide-zinc-100">
                {Array.from({ length: 4 }).map((_, i) => (
                  <div key={i} className="flex items-center justify-between px-5 py-4">
                    <div className="h-4 w-44 animate-pulse rounded bg-zinc-200/70" />
                    <div className="h-4 w-24 animate-pulse rounded bg-zinc-100" />
                  </div>
                ))}
              </div>
            ) : recentJobs.length === 0 ? (
              <div className="px-5 py-14 text-center">
                <FileSpreadsheet className="mx-auto h-7 w-7 text-zinc-300" />
                <div className="mt-3 text-sm font-medium text-zinc-900">
                  No payroll runs yet
                </div>
                <p className="mx-auto mt-1 max-w-xs text-xs text-zinc-500">
                  Upload a monthly payroll CSV or test the flow immediately using our built-in sample sheet.
                </p>
                {isAdmin ? (
                  <button
                    type="button"
                    onClick={handleUploadSample}
                    className="mt-4 inline-flex h-8 items-center gap-1.5 rounded-lg bg-zinc-900 px-3 text-xs font-medium text-white hover:bg-zinc-800"
                  >
                    Upload Sample CSV
                  </button>
                ) : null}
              </div>
            ) : (
              <ul className="divide-y divide-zinc-100">
                {recentJobs.slice(0, 6).map((job) => (
                  <li key={job.jobId}>
                    <Link
                      to={`/jobs/${job.jobId}`}
                      state={{ initialJob: job }}
                      className="flex items-center justify-between gap-4 px-5 py-3.5 transition-colors hover:bg-zinc-50/80"
                    >
                      <div className="min-w-0">
                        <div className="flex items-center gap-2.5">
                          <span className="text-[13px] font-semibold text-zinc-900">
                            {formatPayPeriod(job.payrollMonth)}
                          </span>
                          <span className="font-mono text-[11px] text-zinc-400">
                            #{shortUuid(job.jobId)}
                          </span>
                        </div>
                        <div className="mt-0.5 text-[11px] text-zinc-500 tabular-nums">
                          {formatCount(job.successCount)} employees calculated &middot;{' '}
                          {formatDateTime(job.createdAt)}
                        </div>
                      </div>

                      <div className="flex shrink-0 items-center gap-2">
                        <StatusBadge status={resolveJobDisplayStatus(job)} />
                        <StatusBadge status={job.approvalStatus} />
                        <ChevronRight className="h-4 w-4 text-zinc-400" />
                      </div>
                    </Link>
                  </li>
                ))}
              </ul>
            )}
          </div>

          {/* Attention / Quick Queue */}
          <div className="flex flex-col justify-between rounded-xl bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06] lg:col-span-4">
            <div>
              <div className="border-b border-zinc-100 px-5 py-3.5">
                <h2 className="text-sm font-semibold text-zinc-950">
                  Needs Attention
                </h2>
              </div>

              {loading ? (
                <div className="space-y-3 p-5">
                  <div className="h-4 w-48 animate-pulse rounded bg-zinc-200/70" />
                  <div className="h-4 w-36 animate-pulse rounded bg-zinc-100" />
                </div>
              ) : attentionRuns.length === 0 ? (
                <div className="px-5 py-10 text-center">
                  <CheckCircle2 className="mx-auto h-6 w-6 text-emerald-500" />
                  <div className="mt-2.5 text-xs font-semibold text-zinc-900">
                    All caught up
                  </div>
                  <p className="mt-1 text-xs text-zinc-500">
                    No batches currently waiting for review or sign-off.
                  </p>
                </div>
              ) : (
                <ul className="divide-y divide-zinc-100">
                  {attentionRuns.slice(0, 5).map((job) => (
                    <li key={job.jobId}>
                      <Link
                        to={`/jobs/${job.jobId}`}
                        state={{ initialJob: job }}
                        className="flex items-center justify-between gap-3 px-5 py-3 transition-colors hover:bg-zinc-50"
                      >
                        <div className="min-w-0">
                          <div className="truncate text-xs font-semibold text-zinc-900">
                            {formatPayPeriod(job.payrollMonth)}{' '}
                            <span className="font-mono font-normal text-zinc-400">
                              #{shortUuid(job.jobId)}
                            </span>
                          </div>
                          <div className="mt-0.5 text-[11px] text-zinc-500">
                            {job.status === 'PARTIAL'
                              ? `${formatCount(job.failedCount)} flagged rows to check`
                              : 'Waiting for peer approval'}
                          </div>
                        </div>
                        <ArrowRight className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                      </Link>
                    </li>
                  ))}
                </ul>
              )}
            </div>

            {isAdmin ? (
              <div className="border-t border-zinc-100 bg-zinc-50/70 px-5 py-3.5 rounded-b-xl">
                <div className="flex items-center justify-between gap-2 text-xs">
                  <span className="text-zinc-600">Want to run a quick test?</span>
                  <button
                    type="button"
                    onClick={handleUploadSample}
                    className="font-semibold text-zinc-900 hover:underline whitespace-nowrap"
                  >
                    Load sample CSV &rarr;
                  </button>
                </div>
              </div>
            ) : null}
          </div>
        </div>
      </div>
    );
  }

  // Standalone entry screen when signed out
  return (
    <div className="flex min-h-screen flex-col justify-between bg-[#F8F9FB] text-zinc-950">
      <header className="border-b border-zinc-200/80 bg-white/90 backdrop-blur-sm">
        <div className="mx-auto flex h-15 max-w-[1080px] items-center justify-between px-4 sm:px-6">
          <div className="flex items-center gap-2.5">
            <BrandMark className="h-6 w-6" />
            <span className="text-sm font-semibold tracking-tight text-zinc-950">
              Payroll Engine
            </span>
          </div>

          <div className="flex items-center gap-3">
            <Link
              to="/login"
              className="whitespace-nowrap text-xs font-medium text-zinc-600 hover:text-zinc-950"
            >
              Sign in
            </Link>
            <button
              type="button"
              onClick={handleLaunchConsole}
              className="inline-flex h-8 items-center whitespace-nowrap rounded-lg bg-zinc-900 px-3.5 text-xs font-medium text-white shadow-2xs transition-colors hover:bg-zinc-800"
            >
              Launch Console
            </button>
          </div>
        </div>
      </header>

      <main className="mx-auto flex w-full max-w-[1080px] flex-1 items-center px-4 py-12 sm:px-6">
        <div className="w-full space-y-10">
          <div className="max-w-2xl">
            <h1 className="text-3xl font-semibold tracking-tight text-zinc-950 sm:text-4xl">
              Company payroll runs, reviewed and approved before every payout.
            </h1>
            <p className="mt-3 text-base leading-relaxed text-zinc-600">
              Upload monthly salary sheets, verify pro-rata payouts and flagged rows immediately, and keep approvals separated across two admins.
            </p>
            <div className="mt-7 flex flex-wrap items-center gap-3">
              <button
                type="button"
                onClick={handleLaunchConsole}
                className="inline-flex h-10 items-center gap-2 whitespace-nowrap rounded-lg bg-zinc-900 px-4 text-xs font-medium text-white shadow-2xs transition-colors hover:bg-zinc-800"
              >
                Launch Console
                <ArrowRight className="h-3.5 w-3.5" />
              </button>
              <button
                type="button"
                onClick={handleUploadSample}
                className="inline-flex h-10 items-center gap-2 whitespace-nowrap rounded-lg bg-white px-4 text-xs font-medium text-zinc-800 shadow-2xs ring-1 ring-inset ring-zinc-300 transition-colors hover:bg-zinc-50"
              >
                <Upload className="h-3.5 w-3.5 text-zinc-500" />
                Upload Sample CSV
              </button>
            </div>
          </div>

          <div className="grid grid-cols-1 divide-y divide-zinc-100 overflow-hidden rounded-2xl bg-white shadow-[0_1px_3px_rgba(0,0,0,0.05)] ring-1 ring-zinc-950/[0.06] md:grid-cols-3 md:divide-x md:divide-y-0">
            <div className="p-6">
              <div className="text-xs font-semibold text-zinc-400">01</div>
              <h2 className="mt-2 text-sm font-semibold text-zinc-950">
                Upload CSV Sheet
              </h2>
              <p className="mt-1.5 text-xs leading-relaxed text-zinc-600">
                Preview column mapping and sample employee rows before starting calculation.
              </p>
            </div>

            <div className="p-6">
              <div className="text-xs font-semibold text-zinc-400">02</div>
              <h2 className="mt-2 text-sm font-semibold text-zinc-950">
                Review Payouts &amp; Errors
              </h2>
              <p className="mt-1.5 text-xs leading-relaxed text-zinc-600">
                Inspect pro-rata salaries and isolate invalid rows without stopping valid payouts.
              </p>
            </div>

            <div className="p-6">
              <div className="text-xs font-semibold text-zinc-400">03</div>
              <h2 className="mt-2 text-sm font-semibold text-zinc-950">
                Approve &amp; Export
              </h2>
              <p className="mt-1.5 text-xs leading-relaxed text-zinc-600">
                Require a second HR Admin to approve the run before downloading bank payout files.
              </p>
            </div>
          </div>
        </div>
      </main>

      <footer className="border-t border-zinc-200/70 py-5 text-center text-xs text-zinc-400">
        Payroll Engine &middot; Internal Payroll Management
      </footer>
    </div>
  );
}
