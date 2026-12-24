import { useEffect, useRef, useState, type DragEvent, type FormEvent } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import {
  AlertTriangle,
  CheckCircle2,
  Download,
  FileSpreadsheet,
  Loader2,
  ShieldAlert,
  Sparkles,
  Upload,
} from 'lucide-react';
import { useToast } from '../components/Toast';
import { useAuth } from '../context/AuthContext';
import { ApiError, payrollApi } from '../lib/api';
import { getPayrollMonthWarning } from '../lib/format';

const SAMPLE_CSV_CONTENT = [
  'employee_id,name,monthly_salary,working_days,present_days,bonus',
  'EMP-1001,Aarav Sharma,85000.00,22,22,5000.00',
  'EMP-1002,Priya Verma,92000.00,22,20,3500.00',
  'EMP-1003,Rohan Mehta,64000.00,22,21,0.00',
  'EMP-1004,Ananya Iyer,110000.00,22,22,8000.00',
  'EMP-1005,Vikram Patel,33333.33,30,17,1111.11',
].join('\n');

const REQUIRED_COLUMNS = [
  { name: 'employee_id', label: 'Employee ID', rule: 'Text, max 64 chars' },
  { name: 'name', label: 'Employee Name', rule: 'Full name, max 150 chars' },
  { name: 'monthly_salary', label: 'Monthly Salary', rule: '0 or higher' },
  { name: 'working_days', label: 'Working Days', rule: 'Greater than 0' },
  { name: 'present_days', label: 'Present Days', rule: '0 to working days' },
  { name: 'bonus', label: 'Bonus', rule: '0 or higher' },
];

interface CsvPreview {
  validExtension: boolean;
  headers: string[];
  missingHeaders: string[];
  rows: string[][];
}

function parseCsvLine(line: string): string[] {
  const fields: string[] = [];
  let current = '';
  let inQuotes = false;

  for (let i = 0; i < line.length; i++) {
    const ch = line[i];
    if (ch === '"') {
      if (inQuotes && line[i + 1] === '"') {
        current += '"';
        i++;
      } else {
        inQuotes = !inQuotes;
      }
    } else if (ch === ',' && !inQuotes) {
      fields.push(current.replace(/^\uFEFF/, '').trim());
      current = '';
    } else {
      current += ch;
    }
  }
  fields.push(current.replace(/^\uFEFF/, '').trim());
  return fields;
}

export function UploadPayrollPage() {
  const { isAdmin } = useAuth();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const { showToast } = useToast();
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<CsvPreview | null>(null);
  const [payrollMonth, setPayrollMonth] = useState(() => {
    const now = new Date();
    const y = now.getFullYear();
    const m = String(now.getMonth() + 1).padStart(2, '0');
    return `${y}-${m}`;
  });
  const [dragActive, setDragActive] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function inspectCandidateFile(candidate: File): Promise<CsvPreview> {
    const validExtension = candidate.name.toLowerCase().endsWith('.csv');
    if (!validExtension) {
      return {
        validExtension: false,
        headers: [],
        missingHeaders: REQUIRED_COLUMNS.map((c) => c.name),
        rows: [],
      };
    }

    const head = await candidate.slice(0, 32768).text();
    const lines = head
      .split(/\r?\n/)
      .map((l) => l.trim())
      .filter((l) => l.length > 0);

    const rawHeaders = lines.length > 0 ? parseCsvLine(lines[0]) : [];
    const headers = rawHeaders.map((h) => h.toLowerCase());
    const headerSet = new Set(headers);
    const missingHeaders = REQUIRED_COLUMNS.map((c) => c.name).filter(
      (req) => !headerSet.has(req),
    );
    const rows = lines.slice(1, 6).map((line) => parseCsvLine(line));

    return {
      validExtension: true,
      headers,
      missingHeaders,
      rows,
    };
  }

  async function handleSelectFile(candidate: File | null) {
    setError(null);
    if (!candidate) return;
    setFile(candidate);
    try {
      const check = await inspectCandidateFile(candidate);
      setPreview(check);
    } catch {
      setPreview(null);
    }
  }

  function handleLoadSampleIntoDropzone() {
    const sampleFile = new File([SAMPLE_CSV_CONTENT], 'sample-payroll-batch.csv', {
      type: 'text/csv',
    });
    void handleSelectFile(sampleFile);
    showToast('Loaded sample CSV file.', 'info');
  }

  useEffect(() => {
    if (isAdmin && searchParams.get('sample') === '1' && !file) {
      handleLoadSampleIntoDropzone();
    }
  }, [isAdmin, searchParams]);

  if (!isAdmin) {
    return (
      <div className="rounded-xl bg-white p-6 shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06]">
        <div className="flex items-start gap-3">
          <ShieldAlert className="mt-0.5 h-5 w-5 text-amber-600" />
          <div>
            <h1 className="text-sm font-semibold text-zinc-950">
              Restricted to HR Admins
            </h1>
            <p className="mt-1 text-xs text-zinc-600">
              Your account is set to read-only <span className="font-semibold">Finance Viewer</span> access. Only an HR Admin can upload payroll CSV files.
            </p>
          </div>
        </div>
      </div>
    );
  }

  function handleDrop(e: DragEvent<HTMLDivElement>) {
    e.preventDefault();
    e.stopPropagation();
    setDragActive(false);
    const dropped = e.dataTransfer.files?.[0] ?? null;
    void handleSelectFile(dropped);
  }

  function handleDownloadSample() {
    const blob = new Blob([SAMPLE_CSV_CONTENT], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = 'sample-payroll-batch.csv';
    document.body.appendChild(link);
    link.click();
    link.remove();
    URL.revokeObjectURL(url);
    showToast('Downloaded sample-payroll-batch.csv');
  }

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setError(null);

    if (!file) {
      setError('Select a CSV file before starting payroll.');
      return;
    }

    if (preview && (!preview.validExtension || preview.missingHeaders.length > 0)) {
      setError('Fix the missing CSV columns highlighted below before uploading.');
      return;
    }

    const trimmedMonth = payrollMonth.trim();
    if (trimmedMonth && !/^\d{4}-(0[1-9]|1[0-2])$/.test(trimmedMonth)) {
      setError('Pay month must follow YYYY-MM format (e.g. 2026-12).');
      return;
    }

    setSubmitting(true);
    try {
      const res = await payrollApi.uploadCsv(file, trimmedMonth || undefined);
      showToast(
        res.data.duplicate
          ? 'File already uploaded; opened existing run.'
          : 'Payroll run started.',
        res.data.duplicate ? 'info' : 'success',
      );
      navigate(`/jobs/${res.data.jobId}`, {
        state: {
          initialJob: res.data,
          duplicateDetected: Boolean(res.data.duplicate),
        },
      });
    } catch (err) {
      const msg =
        err instanceof ApiError
          ? err.message
          : 'Upload failed. Check your server connection and CSV file.';
      setError(msg);
      showToast(msg, 'error');
    } finally {
      setSubmitting(false);
    }
  }

  const monthWarning = getPayrollMonthWarning(payrollMonth);
  const precheckBlocked = Boolean(
    preview && (!preview.validExtension || preview.missingHeaders.length > 0),
  );

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <h1 className="text-xl font-semibold tracking-tight text-zinc-950">
            Upload Payroll CSV
          </h1>
          <p className="mt-0.5 text-[13px] text-zinc-500">
            Choose the pay month, preview your spreadsheet columns, and calculate monthly salaries.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            onClick={handleLoadSampleIntoDropzone}
            className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-white px-3 text-xs font-medium text-zinc-700 shadow-2xs ring-1 ring-inset ring-zinc-300 transition-colors hover:bg-zinc-50"
          >
            <Sparkles className="h-3.5 w-3.5 text-zinc-500" />
            Load Sample File
          </button>

          <button
            type="button"
            onClick={handleDownloadSample}
            className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-white px-3 text-xs font-medium text-zinc-700 shadow-2xs ring-1 ring-inset ring-zinc-300 transition-colors hover:bg-zinc-50"
          >
            <Download className="h-3.5 w-3.5 text-zinc-500" />
            Download Sample CSV
          </button>
        </div>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
        <form
          onSubmit={handleSubmit}
          className="space-y-5 rounded-xl bg-white p-6 shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06] lg:col-span-7"
        >
          {error ? (
            <div className="rounded-lg bg-rose-50 px-3 py-2.5 text-xs text-rose-700 ring-1 ring-inset ring-rose-200">
              {error}
            </div>
          ) : null}

          <div className="flex flex-wrap items-end gap-4">
            <div>
              <label
                htmlFor="payroll-month"
                className="mb-1.5 block text-xs font-medium text-zinc-700"
              >
                Pay Month
              </label>
              <input
                id="payroll-month"
                type="month"
                value={payrollMonth}
                onChange={(e) => setPayrollMonth(e.target.value)}
                className="h-9 w-[200px] rounded-lg border border-zinc-300 bg-white px-3 font-mono text-xs text-zinc-900 tabular-nums focus:border-zinc-900 focus:outline-none"
              />
            </div>

            {monthWarning ? (
              <div className="flex items-center gap-1.5 rounded-lg bg-amber-50 px-2.5 py-2 text-[11px] text-amber-800 ring-1 ring-inset ring-amber-200">
                <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                {monthWarning}
              </div>
            ) : null}
          </div>

          <div>
            <div className="mb-1.5 text-xs font-medium text-zinc-700">
              Payroll Sheet (.csv)
            </div>
            <div
              onDragOver={(e) => {
                e.preventDefault();
                setDragActive(true);
              }}
              onDragLeave={() => setDragActive(false)}
              onDrop={handleDrop}
              onClick={() => fileInputRef.current?.click()}
              className={`flex cursor-pointer flex-col items-center justify-center rounded-xl border-2 border-dashed px-4 py-10 text-center transition-colors ${
                dragActive
                  ? 'border-zinc-900 bg-zinc-50'
                  : 'border-zinc-200 bg-zinc-50/60 hover:border-zinc-300 hover:bg-zinc-50'
              }`}
            >
              <input
                ref={fileInputRef}
                type="file"
                accept=".csv,text/csv"
                className="hidden"
                onChange={(e) => void handleSelectFile(e.target.files?.[0] ?? null)}
              />

              {file ? (
                <div className="flex flex-col items-center gap-1.5">
                  <FileSpreadsheet className="h-7 w-7 text-zinc-800" />
                  <div className="text-xs font-semibold text-zinc-900">
                    {file.name}
                  </div>
                  <div className="font-mono text-[11px] text-zinc-500 tabular-nums">
                    {(file.size / 1024).toFixed(1)} KB &middot; Click or drop to replace
                  </div>
                </div>
              ) : (
                <div className="flex flex-col items-center gap-1.5">
                  <Upload className="h-6 w-6 text-zinc-400" />
                  <div className="text-xs font-medium text-zinc-800">
                    Drop your payroll CSV here, or click to browse
                  </div>
                  <div className="text-[11px] text-zinc-500">
                    Comma-separated file exported from Excel or Google Sheets
                  </div>
                </div>
              )}
            </div>
          </div>

          {file && preview ? (
            !preview.validExtension ? (
              <div className="flex items-start gap-2 rounded-lg bg-rose-50 px-3 py-2.5 text-xs text-rose-700 ring-1 ring-inset ring-rose-200">
                <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
                <span>Only `.csv` files are supported. Save Excel sheets as CSV first.</span>
              </div>
            ) : preview.missingHeaders.length > 0 ? (
              <div className="flex items-start gap-2 rounded-lg bg-rose-50 px-3 py-2.5 text-xs text-rose-700 ring-1 ring-inset ring-rose-200">
                <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
                <div>
                  <span className="font-semibold">Missing required columns:</span>{' '}
                  <span className="font-mono">{preview.missingHeaders.join(', ')}</span>
                </div>
              </div>
            ) : preview.rows.length === 0 ? (
              <div className="flex items-start gap-2 rounded-lg bg-amber-50 px-3 py-2.5 text-xs text-amber-800 ring-1 ring-inset ring-amber-200">
                <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
                <span>Columns look right, but no employee rows were found below the header.</span>
              </div>
            ) : (
              <div className="flex items-center gap-2 rounded-lg bg-emerald-50 px-3 py-2 text-xs text-emerald-800 ring-1 ring-inset ring-emerald-200/80">
                <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-600" />
                <span>
                  All 6 required columns matched ({preview.rows.length} preview row{preview.rows.length === 1 ? '' : 's'} shown below).
                </span>
              </div>
            )
          ) : null}

          <div className="flex items-center justify-end gap-2 pt-2">
            {file ? (
              <button
                type="button"
                onClick={() => {
                  setFile(null);
                  setPreview(null);
                  setError(null);
                  if (fileInputRef.current) fileInputRef.current.value = '';
                }}
                className="inline-flex h-9 items-center whitespace-nowrap rounded-lg bg-white px-3 text-xs font-medium text-zinc-700 ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50"
              >
                Clear
              </button>
            ) : null}

            <button
              type="submit"
              disabled={submitting || !file || precheckBlocked}
              className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-zinc-900 px-4 text-xs font-medium text-white shadow-2xs transition-colors hover:bg-zinc-800 disabled:cursor-not-allowed disabled:opacity-45"
            >
              {submitting ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Upload className="h-3.5 w-3.5" />
              )}
              {submitting ? 'Uploading...' : 'Start Payroll Run'}
            </button>
          </div>
        </form>

        {/* Required Columns Sheet */}
        <div className="rounded-xl bg-white p-6 shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06] lg:col-span-5">
          <h2 className="border-b border-zinc-100 pb-3 text-sm font-semibold text-zinc-950">
            Required Spreadsheet Columns
          </h2>
          <p className="mt-3 text-xs leading-relaxed text-zinc-500">
            Any row with an error gets flagged cleanly in a separate list without blocking valid payouts.
          </p>

          <dl className="mt-4 divide-y divide-zinc-100 text-xs">
            {REQUIRED_COLUMNS.map((col) => {
              const present = preview
                ? !preview.missingHeaders.includes(col.name) && preview.validExtension
                : null;
              return (
                <div
                  key={col.name}
                  className="flex items-center justify-between gap-3 py-2.5"
                >
                  <div>
                    <dt className="font-mono font-medium text-zinc-900">{col.name}</dt>
                    <dd className="text-[11px] text-zinc-500">
                      {col.label} &middot; {col.rule}
                    </dd>
                  </div>
                  {present === true ? (
                    <span className="whitespace-nowrap rounded-full bg-emerald-50 px-2 py-0.5 text-[10px] font-medium text-emerald-700 ring-1 ring-inset ring-emerald-200/80">
                      Found
                    </span>
                  ) : present === false ? (
                    <span className="whitespace-nowrap rounded-full bg-rose-50 px-2 py-0.5 text-[10px] font-medium text-rose-700 ring-1 ring-inset ring-rose-200/80">
                      Missing
                    </span>
                  ) : (
                    <span className="whitespace-nowrap rounded-full bg-zinc-100 px-2 py-0.5 text-[10px] font-medium text-zinc-600">
                      Required
                    </span>
                  )}
                </div>
              );
            })}
          </dl>
        </div>
      </div>

      {/* Preview Table */}
      {preview && preview.validExtension && preview.rows.length > 0 ? (
        <div className="overflow-hidden rounded-xl bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06]">
          <div className="border-b border-zinc-200/80 bg-zinc-50/70 px-5 py-3 text-xs font-semibold text-zinc-800">
            File Preview (First {preview.rows.length} rows)
          </div>
          <div className="overflow-x-auto">
            <table className="w-full min-w-[680px] border-collapse text-left text-xs">
              <thead>
                <tr className="border-b border-zinc-200/80 bg-white text-[11px] font-medium text-zinc-500">
                  {preview.headers.map((h, i) => (
                    <th key={`${h}-${i}`} className="px-5 py-2.5 font-mono">
                      {h}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody className="divide-y divide-zinc-100 font-mono text-[11px] tabular-nums">
                {preview.rows.map((r, rIdx) => (
                  <tr key={rIdx} className="hover:bg-zinc-50/80">
                    {preview.headers.map((_, cIdx) => (
                      <td key={cIdx} className="px-5 py-2.5 text-zinc-700">
                        {r[cIdx] ?? '—'}
                      </td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      ) : null}
    </div>
  );
}
