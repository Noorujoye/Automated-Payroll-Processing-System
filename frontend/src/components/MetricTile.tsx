interface MetricTileProps {
  label: string;
  value: string;
  hint?: string;
  loading?: boolean;
  tone?: 'default' | 'amber' | 'emerald' | 'indigo';
  embedded?: boolean;
}

const VALUE_TONES: Record<NonNullable<MetricTileProps['tone']>, string> = {
  default: 'text-zinc-950',
  amber: 'text-amber-700',
  emerald: 'text-emerald-700',
  indigo: 'text-indigo-700',
};

export function MetricTile({
  label,
  value,
  hint,
  loading = false,
  tone = 'default',
  embedded = false,
}: MetricTileProps) {
  return (
    <div
      className={
        embedded
          ? 'px-5 py-4'
          : 'rounded-xl bg-white px-5 py-4 shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06]'
      }
    >
      <div className="text-[12px] font-medium text-zinc-500">{label}</div>
      {loading ? (
        <div className="mt-2 h-7 w-24 animate-pulse rounded-md bg-zinc-200/80" />
      ) : (
        <div
          className={`mt-1 text-2xl font-semibold tracking-tight tabular-nums ${VALUE_TONES[tone]}`}
        >
          {value}
        </div>
      )}
      {hint ? (
        <div className="mt-1 text-[11px] text-zinc-400 tabular-nums">{hint}</div>
      ) : null}
    </div>
  );
}
