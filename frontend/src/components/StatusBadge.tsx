import type { ApprovalStatus, JobStatus, NotificationType } from '../types/api';

export type DisplayBadgeStatus =
  | JobStatus
  | ApprovalStatus
  | NotificationType
  | 'CANCELLING'
  | 'CANCELLED';

const STATUS_STYLES: Record<
  DisplayBadgeStatus,
  { pill: string; dot: string; label: string }
> = {
  QUEUED: {
    pill: 'bg-zinc-100/80 text-zinc-700 ring-1 ring-inset ring-zinc-200',
    dot: 'bg-zinc-500',
    label: 'Queued',
  },
  PROCESSING: {
    pill: 'bg-sky-50 text-sky-700 ring-1 ring-inset ring-sky-200/80',
    dot: 'bg-sky-600 animate-pulse',
    label: 'Processing',
  },
  CANCELLING: {
    pill: 'bg-amber-50 text-amber-800 ring-1 ring-inset ring-amber-200/80',
    dot: 'bg-amber-500 animate-pulse',
    label: 'Cancelling',
  },
  CANCELLED: {
    pill: 'bg-zinc-100 text-zinc-600 ring-1 ring-inset ring-zinc-200',
    dot: 'bg-zinc-400',
    label: 'Cancelled',
  },
  COMPLETED: {
    pill: 'bg-emerald-50 text-emerald-700 ring-1 ring-inset ring-emerald-200/80',
    dot: 'bg-emerald-600',
    label: 'Completed',
  },
  PARTIAL: {
    pill: 'bg-amber-50 text-amber-800 ring-1 ring-inset ring-amber-200/80',
    dot: 'bg-amber-600',
    label: 'Needs Review',
  },
  FAILED: {
    pill: 'bg-rose-50 text-rose-700 ring-1 ring-inset ring-rose-200/80',
    dot: 'bg-rose-600',
    label: 'Failed',
  },
  PENDING_APPROVAL: {
    pill: 'bg-amber-50 text-amber-800 ring-1 ring-inset ring-amber-200/80',
    dot: 'bg-amber-500',
    label: 'Needs Approval',
  },
  APPROVED: {
    pill: 'bg-emerald-50 text-emerald-700 ring-1 ring-inset ring-emerald-200/80',
    dot: 'bg-emerald-600',
    label: 'Approved',
  },
  VOIDED: {
    pill: 'bg-zinc-100 text-zinc-600 ring-1 ring-inset ring-zinc-200',
    dot: 'bg-zinc-400',
    label: 'Voided',
  },
  SUCCESS: {
    pill: 'bg-emerald-50 text-emerald-700 ring-1 ring-inset ring-emerald-200/80',
    dot: 'bg-emerald-600',
    label: 'Completed',
  },
  WARNING: {
    pill: 'bg-amber-50 text-amber-800 ring-1 ring-inset ring-amber-200/80',
    dot: 'bg-amber-500',
    label: 'Needs Review',
  },
  ERROR: {
    pill: 'bg-rose-50 text-rose-700 ring-1 ring-inset ring-rose-200/80',
    dot: 'bg-rose-600',
    label: 'Error',
  },
};

export function resolveJobDisplayStatus(job: {
  status: JobStatus;
  approvalStatus: ApprovalStatus;
  cancelRequested?: boolean;
}): DisplayBadgeStatus {
  if (
    job.cancelRequested &&
    (job.status === 'QUEUED' || job.status === 'PROCESSING')
  ) {
    return 'CANCELLING';
  }
  if (
    job.status === 'FAILED' &&
    (job.approvalStatus === 'VOIDED' || job.cancelRequested)
  ) {
    return 'CANCELLED';
  }
  return job.status;
}

export function StatusBadge({ status }: { status: DisplayBadgeStatus }) {
  const cfg = STATUS_STYLES[status] ?? {
    pill: 'bg-zinc-100 text-zinc-700 ring-1 ring-inset ring-zinc-200',
    dot: 'bg-zinc-400',
    label: status,
  };

  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 text-[11px] font-medium leading-4 whitespace-nowrap ${cfg.pill}`}
    >
      <span className={`h-1.5 w-1.5 rounded-full ${cfg.dot}`} />
      {cfg.label}
    </span>
  );
}
