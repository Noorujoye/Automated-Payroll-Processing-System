import type { ReactNode } from 'react';
import { BrowserRouter, Navigate, Route, Routes, useSearchParams } from 'react-router-dom';
import { AppShell } from './components/AppShell';
import { ToastProvider } from './components/Toast';
import { AuthProvider, useAuth } from './context/AuthContext';
import { JobDetailPage } from './pages/JobDetailPage';
import { JobsListPage } from './pages/JobsListPage';
import { LandingPage } from './pages/LandingPage';
import { LoginPage } from './pages/LoginPage';
import { NotificationsPage } from './pages/NotificationsPage';
import { TeamAccessPage } from './pages/TeamAccessPage';
import { UploadPayrollPage } from './pages/UploadPayrollPage';

function ProtectedRoute({ children }: { children: ReactNode }) {
  const { user } = useAuth();
  if (!user) {
    return <Navigate to="/login" replace />;
  }
  return <>{children}</>;
}

function PublicOnlyRoute({ children }: { children: ReactNode }) {
  const { user } = useAuth();
  const [searchParams] = useSearchParams();
  const nextPath = searchParams.get('next') || '/jobs';
  if (user) {
    return <Navigate to={nextPath.startsWith('/') ? nextPath : '/jobs'} replace />;
  }
  return <>{children}</>;
}

function RootShellOrLanding() {
  const { user } = useAuth();
  if (!user) {
    return <LandingPage isStandalone />;
  }
  return <AppShell />;
}

export function App() {
  return (
    <ToastProvider>
      <AuthProvider>
        <BrowserRouter>
          <Routes>
            <Route
              path="/login"
              element={
                <PublicOnlyRoute>
                  <LoginPage />
                </PublicOnlyRoute>
              }
            />

            <Route path="/" element={<RootShellOrLanding />}>
              <Route index element={<LandingPage />} />
            </Route>

            <Route
              element={
                <ProtectedRoute>
                  <AppShell />
                </ProtectedRoute>
              }
            >
              <Route path="/jobs" element={<JobsListPage />} />
              <Route path="/jobs/:jobId" element={<JobDetailPage />} />
              <Route path="/upload" element={<UploadPayrollPage />} />
              <Route path="/notifications" element={<NotificationsPage />} />
              <Route path="/team" element={<TeamAccessPage />} />
            </Route>

            <Route path="*" element={<Navigate to="/" replace />} />
          </Routes>
        </BrowserRouter>
      </AuthProvider>
    </ToastProvider>
  );
}

export default App;
