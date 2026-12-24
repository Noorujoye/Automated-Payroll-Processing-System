import { useCallback, useEffect, useState } from 'react';
import { Link, NavLink, Outlet, useLocation } from 'react-router-dom';
import {
  Bell,
  FileSpreadsheet,
  Home,
  LogOut,
  Menu,
  Plus,
  Upload,
  Users,
  X,
} from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { notificationApi } from '../lib/api';
import { formatRoleLabel } from '../lib/format';
import { BrandMark } from './BrandMark';

export const NOTIFICATIONS_UPDATED_EVENT = 'payroll:notifications-updated';
export const SSE_STATE_EVENT = 'payroll:sse-state';

export function emitNotificationsUpdated() {
  window.dispatchEvent(new Event(NOTIFICATIONS_UPDATED_EVENT));
}

export function emitSseStreamState(activeCount: number) {
  window.dispatchEvent(
    new CustomEvent<{ activeCount: number }>(SSE_STATE_EVENT, {
      detail: { activeCount },
    }),
  );
}

function resolveSectionLabel(pathname: string): string {
  if (pathname === '/') return 'Overview';
  if (pathname === '/jobs') return 'Payroll Runs';
  if (pathname.startsWith('/jobs/')) return 'Pay Run Details';
  if (pathname === '/upload') return 'Upload CSV';
  if (pathname === '/notifications') return 'Notifications';
  if (pathname === '/team') return 'Team Access';
  return 'Workspace';
}

export function AppShell() {
  const { user, isAdmin, logout } = useAuth();
  const location = useLocation();
  const [unreadCount, setUnreadCount] = useState(0);
  const [activeUpdates, setActiveUpdates] = useState(0);
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);

  const fetchUnreadCount = useCallback(async () => {
    try {
      const res = await notificationApi.unreadCount();
      setUnreadCount(res.data.unreadCount);
    } catch {
      // Non-blocking polling failure
    }
  }, []);

  useEffect(() => {
    void fetchUnreadCount();
    const timer = window.setInterval(() => {
      void fetchUnreadCount();
    }, 20000);
    const notifHandler = () => {
      void fetchUnreadCount();
    };
    const streamHandler = (event: Event) => {
      const custom = event as CustomEvent<{ activeCount?: number }>;
      setActiveUpdates(custom.detail?.activeCount ?? 0);
    };
    window.addEventListener(NOTIFICATIONS_UPDATED_EVENT, notifHandler);
    window.addEventListener(SSE_STATE_EVENT, streamHandler);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener(NOTIFICATIONS_UPDATED_EVENT, notifHandler);
      window.removeEventListener(SSE_STATE_EVENT, streamHandler);
    };
  }, [fetchUnreadCount]);

  const navLinkClass = ({ isActive }: { isActive: boolean }) =>
    `group flex items-center justify-between rounded-lg px-3 py-2 text-[13px] font-medium whitespace-nowrap transition-all duration-150 ${
      isActive
        ? 'bg-white text-zinc-950 shadow-[0_1px_2px_rgba(0,0,0,0.05)] ring-1 ring-zinc-950/[0.06]'
        : 'text-zinc-600 hover:bg-zinc-200/50 hover:text-zinc-900'
    }`;

  const initials = (user?.fullName ?? user?.email ?? 'U')
    .split(/\s+/)
    .slice(0, 2)
    .map((p) => p[0]?.toUpperCase() ?? '')
    .join('');

  const sidebarContent = (
    <>
      <div>
        <div className="flex h-14 items-center gap-2.5 px-5">
          <BrandMark className="h-6 w-6 shrink-0" />
          <span className="truncate text-[14px] font-semibold tracking-tight text-zinc-950">
            Payroll Engine
          </span>
        </div>

        <nav className="mt-2 space-y-6 px-3">
          <div>
            <div className="mb-1.5 px-3 text-[11px] font-medium text-zinc-400">
              Workspace
            </div>
            <div className="space-y-1">
              <NavLink
                to="/"
                end
                className={navLinkClass}
                onClick={() => setMobileMenuOpen(false)}
              >
                <span className="flex items-center gap-2.5">
                  <Home className="h-4 w-4 shrink-0 text-zinc-500 group-hover:text-zinc-800" />
                  Overview
                </span>
              </NavLink>

              <NavLink
                to="/jobs"
                className={navLinkClass}
                onClick={() => setMobileMenuOpen(false)}
              >
                <span className="flex items-center gap-2.5">
                  <FileSpreadsheet className="h-4 w-4 shrink-0 text-zinc-500 group-hover:text-zinc-800" />
                  Payroll Runs
                </span>
              </NavLink>

              <NavLink
                to="/notifications"
                className={navLinkClass}
                onClick={() => setMobileMenuOpen(false)}
              >
                <span className="flex items-center gap-2.5">
                  <Bell className="h-4 w-4 shrink-0 text-zinc-500 group-hover:text-zinc-800" />
                  Notifications
                </span>
                {unreadCount > 0 ? (
                  <span className="rounded-full bg-amber-100 px-2 py-0.5 text-[10px] font-semibold leading-none text-amber-800 tabular-nums">
                    {unreadCount > 99 ? '99+' : unreadCount}
                  </span>
                ) : null}
              </NavLink>
            </div>
          </div>

          <div>
            <div className="mb-1.5 flex items-center justify-between px-3">
              <span className="text-[11px] font-medium text-zinc-400">
                Administration
              </span>
              {!isAdmin ? (
                <span className="text-[10px] text-zinc-400">View only</span>
              ) : null}
            </div>
            <div className="space-y-1">
              <NavLink
                to="/upload"
                className={navLinkClass}
                onClick={() => setMobileMenuOpen(false)}
              >
                <span className="flex items-center gap-2.5">
                  <Upload className="h-4 w-4 shrink-0 text-zinc-500 group-hover:text-zinc-800" />
                  Upload CSV
                </span>
              </NavLink>

              <NavLink
                to="/team"
                className={navLinkClass}
                onClick={() => setMobileMenuOpen(false)}
              >
                <span className="flex items-center gap-2.5">
                  <Users className="h-4 w-4 shrink-0 text-zinc-500 group-hover:text-zinc-800" />
                  Team Access
                </span>
              </NavLink>
            </div>
          </div>
        </nav>
      </div>

      <div className="border-t border-zinc-200/80 p-3">
        <div className="flex items-center gap-2.5 rounded-lg p-2 transition-colors hover:bg-zinc-200/40">
          <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-zinc-200 text-xs font-semibold text-zinc-700">
            {initials || 'U'}
          </div>
          <div className="min-w-0 flex-1">
            <div className="truncate text-xs font-semibold text-zinc-900">
              {user?.fullName}
            </div>
            <div className="truncate text-[11px] text-zinc-500">
              {formatRoleLabel(user?.role)}
            </div>
          </div>
          <button
            type="button"
            onClick={logout}
            title="Sign out"
            aria-label="Sign out"
            className="shrink-0 rounded-md p-1.5 text-zinc-400 hover:bg-white hover:text-zinc-800 hover:shadow-2xs"
          >
            <LogOut className="h-3.5 w-3.5" />
          </button>
        </div>
      </div>
    </>
  );

  return (
    <div className="min-h-screen bg-[#F8F9FB] text-zinc-950 md:flex">
      {/* Desktop recessed navigation rail */}
      <aside className="hidden md:sticky md:top-0 md:flex md:h-screen md:w-[240px] md:shrink-0 md:flex-col md:justify-between md:border-r md:border-zinc-200/80 md:bg-[#F3F4F6]/80">
        {sidebarContent}
      </aside>

      {/* Mobile header */}
      <div className="sticky top-0 z-20 flex items-center justify-between border-b border-zinc-200 bg-white/95 px-4 py-3 backdrop-blur-sm md:hidden">
        <div className="flex items-center gap-2">
          <BrandMark className="h-5 w-5" />
          <span className="text-sm font-semibold tracking-tight text-zinc-950">
            Payroll Engine
          </span>
        </div>
        <div className="flex items-center gap-2">
          {activeUpdates > 0 ? (
            <span className="inline-flex items-center gap-1.5 rounded-full bg-emerald-50 px-2 py-0.5 text-[10px] font-medium text-emerald-700 ring-1 ring-inset ring-emerald-200">
              <span className="h-1.5 w-1.5 rounded-full bg-emerald-500 animate-pulse" />
              Live
            </span>
          ) : null}
          <button
            type="button"
            onClick={() => setMobileMenuOpen((open) => !open)}
            aria-label="Toggle navigation"
            className="rounded-md p-1.5 text-zinc-600 ring-1 ring-inset ring-zinc-200 hover:bg-zinc-50"
          >
            {mobileMenuOpen ? <X className="h-4 w-4" /> : <Menu className="h-4 w-4" />}
          </button>
        </div>
      </div>

      {mobileMenuOpen ? (
        <div className="border-b border-zinc-200 bg-[#F3F4F6] md:hidden">
          {sidebarContent}
        </div>
      ) : null}

      <div className="flex min-w-0 flex-1 flex-col">
        {/* Clean Top Workspace Bar */}
        <header className="sticky top-0 z-10 hidden h-14 items-center justify-between border-b border-zinc-200/80 bg-[#F8F9FB]/90 px-8 backdrop-blur-md md:flex">
          <div className="flex items-center gap-2 text-[13px]">
            <span className="font-medium text-zinc-400">Payroll</span>
            <span className="text-zinc-300">/</span>
            <span className="font-semibold text-zinc-900">
              {resolveSectionLabel(location.pathname)}
            </span>
          </div>

          <div className="flex items-center gap-3">
            {activeUpdates > 0 ? (
              <span className="inline-flex items-center gap-1.5 rounded-full bg-emerald-50 px-2.5 py-1 text-[11px] font-medium whitespace-nowrap text-emerald-700 ring-1 ring-inset ring-emerald-200/80">
                <span className="h-1.5 w-1.5 rounded-full bg-emerald-500 animate-pulse" />
                Updating live
              </span>
            ) : null}

            {isAdmin && location.pathname !== '/upload' ? (
              <Link
                to="/upload"
                className="inline-flex h-8 items-center gap-1.5 whitespace-nowrap rounded-lg bg-zinc-900 px-3 text-xs font-medium text-white shadow-2xs transition-colors hover:bg-zinc-800"
              >
                <Plus className="h-3.5 w-3.5" />
                New Pay Run
              </Link>
            ) : null}
          </div>
        </header>

        <main className="min-w-0 flex-1">
          <div className="mx-auto max-w-[1280px] px-4 py-7 sm:px-8">
            <Outlet />
          </div>
        </main>
      </div>
    </div>
  );
}
