import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { Loader2, Search, ShieldAlert, UserPlus, X } from 'lucide-react';
import { useToast } from '../components/Toast';
import { useAuth } from '../context/AuthContext';
import { ApiError, authApi } from '../lib/api';
import { formatDateTime, formatRoleLabel } from '../lib/format';
import type { UserRole } from '../types/api';

interface TeamMemberEntry {
  userId: string;
  fullName: string;
  email: string;
  role: UserRole;
  createdAt: string;
}

const SESSION_MEMBERS_KEY = 'payroll_provisioned_members';

function loadSavedMembers(): TeamMemberEntry[] {
  const raw = localStorage.getItem(SESSION_MEMBERS_KEY);
  if (!raw) return [];
  try {
    return JSON.parse(raw) as TeamMemberEntry[];
  } catch {
    return [];
  }
}

export function TeamAccessPage() {
  const { user, isAdmin } = useAuth();
  const { showToast } = useToast();

  const [inviteOpen, setInviteOpen] = useState(false);
  const [fullName, setFullName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [role, setRole] = useState<UserRole>('HR_ADMIN');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const [searchQuery, setSearchQuery] = useState('');
  const [roleFilter, setRoleFilter] = useState<UserRole | ''>('');
  const [savedMembers, setSavedMembers] = useState<TeamMemberEntry[]>(() =>
    loadSavedMembers(),
  );

  useEffect(() => {
    if (!inviteOpen) return;
    function onKeyDown(e: KeyboardEvent) {
      if (e.key === 'Escape' && !submitting) {
        setInviteOpen(false);
      }
    }
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [inviteOpen, submitting]);

  const directory = useMemo(() => {
    const map = new Map<string, TeamMemberEntry & { isCurrentSession?: boolean }>();

    if (user) {
      map.set(user.email.toLowerCase(), {
        userId: user.userId,
        fullName: user.fullName,
        email: user.email,
        role: user.role,
        createdAt: new Date().toISOString(),
        isCurrentSession: true,
      });
    }

    for (const m of savedMembers) {
      const key = m.email.toLowerCase();
      if (!map.has(key)) {
        map.set(key, m);
      }
    }

    const q = searchQuery.trim().toLowerCase();
    return Array.from(map.values()).filter((m) => {
      if (roleFilter && m.role !== roleFilter) return false;
      if (!q) return true;
      return (
        m.fullName.toLowerCase().includes(q) ||
        m.email.toLowerCase().includes(q) ||
        formatRoleLabel(m.role).toLowerCase().includes(q)
      );
    });
  }, [user, savedMembers, searchQuery, roleFilter]);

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
              Your account is set to read-only <span className="font-semibold">Finance Viewer</span> access. Ask an HR Admin to add new team members.
            </p>
          </div>
        </div>
      </div>
    );
  }

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setError(null);

    if (password.length < 8) {
      setError('Password must be at least 8 characters.');
      return;
    }

    setSubmitting(true);
    try {
      const res = await authApi.createUser(
        email.trim(),
        fullName.trim(),
        password,
        role,
      );

      const newEntry: TeamMemberEntry = {
        userId: res.data.userId,
        fullName: res.data.fullName,
        email: res.data.email,
        role: res.data.role,
        createdAt: new Date().toISOString(),
      };
      setSavedMembers((prev) => {
        const updated = [
          newEntry,
          ...prev.filter((p) => p.email.toLowerCase() !== newEntry.email.toLowerCase()),
        ];
        localStorage.setItem(SESSION_MEMBERS_KEY, JSON.stringify(updated));
        return updated;
      });

      showToast(`Added ${res.data.fullName} as ${formatRoleLabel(res.data.role)}`);
      setFullName('');
      setEmail('');
      setPassword('');
      setInviteOpen(false);
    } catch (err) {
      const msg =
        err instanceof ApiError ? err.message : 'Unable to create account.';
      setError(msg);
      showToast(msg, 'error');
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <h1 className="text-xl font-semibold tracking-tight text-zinc-950">
            Team Access
          </h1>
          <p className="mt-0.5 text-[13px] text-zinc-500">
            Manage who can upload CSV files, approve peer payroll runs, or view payout reports.
          </p>
        </div>

        <button
          type="button"
          onClick={() => {
            setError(null);
            setInviteOpen(true);
          }}
          className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-zinc-900 px-3.5 text-xs font-medium text-white shadow-2xs transition-colors hover:bg-zinc-800"
        >
          <UserPlus className="h-3.5 w-3.5" />
          Add Member
        </button>
      </div>

      {/* Unified Team Accounts Sheet */}
      <div className="overflow-hidden rounded-xl bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)] ring-1 ring-zinc-950/[0.06]">
        <div className="flex flex-col gap-3 border-b border-zinc-200/80 px-5 py-3.5 sm:flex-row sm:items-center sm:justify-between">
          <div>
            <h2 className="text-sm font-semibold text-zinc-950">Members</h2>
            <p className="text-[11px] text-zinc-500">
              Active operator session and accounts added from this workspace.
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <div className="relative">
              <Search className="pointer-events-none absolute top-2.5 left-2.5 h-3.5 w-3.5 text-zinc-400" />
              <input
                type="text"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder="Search name or email..."
                aria-label="Search team members"
                className="h-8 w-48 rounded-lg border border-zinc-300 bg-white pr-2.5 pl-8 text-xs text-zinc-900 placeholder:text-zinc-400 focus:border-zinc-900 focus:outline-none"
              />
            </div>

            <select
              value={roleFilter}
              onChange={(e) => setRoleFilter(e.target.value as UserRole | '')}
              aria-label="Filter by role"
              className="h-8 rounded-lg border border-zinc-300 bg-white px-2.5 text-xs text-zinc-800 focus:border-zinc-900 focus:outline-none"
            >
              <option value="">All roles</option>
              <option value="HR_ADMIN">HR Admin</option>
              <option value="FINANCE_VIEWER">Finance Viewer</option>
            </select>
          </div>
        </div>

        <div className="overflow-x-auto">
          <table className="w-full min-w-[600px] border-collapse text-left text-xs">
            <thead>
              <tr className="border-b border-zinc-200/80 bg-zinc-50/70 text-[11px] font-medium text-zinc-500">
                <th className="px-5 py-2.5">Member</th>
                <th className="px-4 py-2.5">Role</th>
                <th className="px-4 py-2.5">Access Scope</th>
                <th className="px-4 py-2.5">Status</th>
                <th className="px-5 py-2.5 text-right">Added</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-zinc-100">
              {directory.length === 0 ? (
                <tr>
                  <td colSpan={5} className="px-5 py-12 text-center text-zinc-500">
                    No matching team members found.
                  </td>
                </tr>
              ) : (
                directory.map((member) => {
                  const initials = member.fullName
                    .split(/\s+/)
                    .slice(0, 2)
                    .map((p) => p[0]?.toUpperCase() ?? '')
                    .join('');
                  return (
                    <tr key={member.email} className="hover:bg-zinc-50/80">
                      <td className="px-5 py-3.5">
                        <div className="flex items-center gap-3">
                          <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-zinc-100 text-[11px] font-semibold text-zinc-700 ring-1 ring-inset ring-zinc-200">
                            {initials || 'U'}
                          </div>
                          <div>
                            <div className="font-semibold text-zinc-900">
                              {member.fullName}
                            </div>
                            <div className="font-mono text-[11px] text-zinc-500">
                              {member.email}
                            </div>
                          </div>
                        </div>
                      </td>
                      <td className="px-4 py-3.5 whitespace-nowrap">
                        <span
                          className={`inline-block rounded-full px-2.5 py-0.5 text-[11px] font-medium ring-1 ring-inset ${
                            member.role === 'HR_ADMIN'
                              ? 'bg-zinc-900 text-white ring-zinc-900'
                              : 'bg-zinc-100 text-zinc-700 ring-zinc-200'
                          }`}
                        >
                          {formatRoleLabel(member.role)}
                        </span>
                      </td>
                      <td className="px-4 py-3.5 text-zinc-600">
                        {member.role === 'HR_ADMIN'
                          ? 'Upload CSV, cancel/retry, approve peer runs'
                          : 'View runs and export reports'}
                      </td>
                      <td className="px-4 py-3.5 whitespace-nowrap">
                        {member.isCurrentSession ? (
                          <span className="inline-flex items-center gap-1.5 rounded-full bg-emerald-50 px-2.5 py-0.5 text-[11px] font-medium text-emerald-700 ring-1 ring-inset ring-emerald-200/80">
                            <span className="h-1.5 w-1.5 rounded-full bg-emerald-600" />
                            Signed In
                          </span>
                        ) : (
                          <span className="text-[11px] text-zinc-500">Active</span>
                        )}
                      </td>
                      <td className="px-5 py-3.5 text-right text-[11px] text-zinc-500 tabular-nums whitespace-nowrap">
                        {member.isCurrentSession
                          ? 'Current session'
                          : formatDateTime(member.createdAt)}
                      </td>
                    </tr>
                  );
                })
              )}
            </tbody>
          </table>
        </div>
      </div>

      {/* Add Member Modal */}
      {inviteOpen ? (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-zinc-900/40 p-4 backdrop-blur-[1px]"
          role="dialog"
          aria-modal="true"
          aria-labelledby="add-member-title"
          onClick={() => {
            if (!submitting) setInviteOpen(false);
          }}
        >
          <div
            className="w-full max-w-md rounded-2xl bg-white p-6 shadow-xl ring-1 ring-zinc-950/[0.08]"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-start justify-between gap-3">
              <div>
                <h2
                  id="add-member-title"
                  className="text-base font-semibold text-zinc-950"
                >
                  Add Team Member
                </h2>
                <p className="mt-0.5 text-xs text-zinc-500">
                  Create credentials for a colleague to access Payroll Engine.
                </p>
              </div>
              <button
                type="button"
                disabled={submitting}
                onClick={() => setInviteOpen(false)}
                aria-label="Close modal"
                className="rounded-md p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-600"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            {error ? (
              <div className="mt-4 rounded-lg bg-rose-50 px-3 py-2 text-xs text-rose-700 ring-1 ring-inset ring-rose-200">
                {error}
              </div>
            ) : null}

            <form onSubmit={handleSubmit} className="mt-5 space-y-4">
              <div>
                <label
                  htmlFor="team-fullName"
                  className="mb-1.5 block text-xs font-medium text-zinc-700"
                >
                  Full Name
                </label>
                <input
                  id="team-fullName"
                  type="text"
                  required
                  minLength={2}
                  maxLength={100}
                  value={fullName}
                  onChange={(e) => setFullName(e.target.value)}
                  placeholder="Aarav Sharma"
                  className="h-9.5 w-full rounded-lg border border-zinc-300 bg-white px-3 text-sm text-zinc-900 focus:border-zinc-900 focus:outline-none"
                />
              </div>

              <div>
                <label
                  htmlFor="team-email"
                  className="mb-1.5 block text-xs font-medium text-zinc-700"
                >
                  Work Email
                </label>
                <input
                  id="team-email"
                  type="email"
                  required
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  placeholder="reviewer@company.com"
                  className="h-9.5 w-full rounded-lg border border-zinc-300 bg-white px-3 text-sm text-zinc-900 focus:border-zinc-900 focus:outline-none"
                />
              </div>

              <div>
                <label
                  htmlFor="team-password"
                  className="mb-1.5 block text-xs font-medium text-zinc-700"
                >
                  Initial Password
                </label>
                <input
                  id="team-password"
                  type="password"
                  required
                  minLength={8}
                  maxLength={64}
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  placeholder="Minimum 8 characters"
                  className="h-9.5 w-full rounded-lg border border-zinc-300 bg-white px-3 text-sm text-zinc-900 focus:border-zinc-900 focus:outline-none"
                />
              </div>

              <div>
                <div className="mb-1.5 text-xs font-medium text-zinc-700">Role</div>
                <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                  <label
                    className={`cursor-pointer rounded-lg border p-3 text-xs transition-colors ${
                      role === 'HR_ADMIN'
                        ? 'border-zinc-900 bg-zinc-50'
                        : 'border-zinc-200 hover:bg-zinc-50/70'
                    }`}
                  >
                    <div className="flex items-center gap-2 font-semibold text-zinc-900">
                      <input
                        type="radio"
                        name="role"
                        value="HR_ADMIN"
                        checked={role === 'HR_ADMIN'}
                        onChange={() => setRole('HR_ADMIN')}
                        className="accent-zinc-900"
                      />
                      HR Admin
                    </div>
                    <p className="mt-1 text-[11px] text-zinc-500">
                      Upload CSVs &amp; approve peer runs.
                    </p>
                  </label>

                  <label
                    className={`cursor-pointer rounded-lg border p-3 text-xs transition-colors ${
                      role === 'FINANCE_VIEWER'
                        ? 'border-zinc-900 bg-zinc-50'
                        : 'border-zinc-200 hover:bg-zinc-50/70'
                    }`}
                  >
                    <div className="flex items-center gap-2 font-semibold text-zinc-900">
                      <input
                        type="radio"
                        name="role"
                        value="FINANCE_VIEWER"
                        checked={role === 'FINANCE_VIEWER'}
                        onChange={() => setRole('FINANCE_VIEWER')}
                        className="accent-zinc-900"
                      />
                      Finance Viewer
                    </div>
                    <p className="mt-1 text-[11px] text-zinc-500">
                      View runs &amp; export reports only.
                    </p>
                  </label>
                </div>
              </div>

              <div className="flex items-center justify-end gap-2 pt-2">
                <button
                  type="button"
                  disabled={submitting}
                  onClick={() => setInviteOpen(false)}
                  className="inline-flex h-9 items-center whitespace-nowrap rounded-lg bg-white px-3.5 text-xs font-medium text-zinc-700 ring-1 ring-inset ring-zinc-300 hover:bg-zinc-50"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={submitting}
                  className="inline-flex h-9 items-center gap-1.5 whitespace-nowrap rounded-lg bg-zinc-900 px-4 text-xs font-medium text-white shadow-2xs hover:bg-zinc-800 disabled:opacity-50"
                >
                  {submitting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : null}
                  {submitting ? 'Creating...' : 'Create Account'}
                </button>
              </div>
            </form>
          </div>
        </div>
      ) : null}
    </div>
  );
}
