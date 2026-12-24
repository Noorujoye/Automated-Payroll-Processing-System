export function BrandMark({ className = 'h-5 w-5' }: { className?: string }) {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      className={className}
      aria-hidden="true"
    >
      <rect width="24" height="24" rx="5" className="fill-zinc-900" />
      <path
        d="M6.5 8.5H17.5M6.5 12H14M6.5 15.5H11"
        stroke="white"
        strokeWidth="1.9"
        strokeLinecap="round"
      />
      <circle cx="16.5" cy="15.5" r="1.6" className="fill-emerald-400" />
    </svg>
  );
}
