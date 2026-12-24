import React, { createContext, useCallback, useContext, useEffect, useState } from 'react';
import { authApi, setUnauthorizedHandler } from '../lib/api';
import type { AuthUser } from '../types/api';

interface AuthContextValue {
  user: AuthUser | null;
  isAdmin: boolean;
  login: (email: string, password: string) => Promise<void>;
  register: (email: string, fullName: string, password: string) => Promise<void>;
  logout: () => void;
}

const STORAGE_KEY = 'payroll_auth_session';

const AuthContext = createContext<AuthContextValue | null>(null);

function loadStoredSession(): AuthUser | null {
  const raw = localStorage.getItem(STORAGE_KEY);
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw) as AuthUser;
    if (!parsed.token || !parsed.email || !parsed.role) return null;
    return parsed;
  } catch {
    return null;
  }
}

export function AuthProvider({ children }: { children: React.ReactNode }) {
  const [user, setUser] = useState<AuthUser | null>(() => loadStoredSession());

  const persistUser = useCallback((session: AuthUser | null) => {
    setUser(session);
    if (session) {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(session));
    } else {
      localStorage.removeItem(STORAGE_KEY);
    }
  }, []);

  const logout = useCallback(() => {
    persistUser(null);
  }, [persistUser]);

  useEffect(() => {
    setUnauthorizedHandler(() => {
      persistUser(null);
    });
  }, [persistUser]);

  const login = useCallback(
    async (email: string, password: string) => {
      const res = await authApi.login(email, password);
      persistUser(res.data);
    },
    [persistUser],
  );

  const register = useCallback(
    async (email: string, fullName: string, password: string) => {
      const res = await authApi.register(email, fullName, password);
      persistUser(res.data);
    },
    [persistUser],
  );

  return (
    <AuthContext.Provider
      value={{
        user,
        isAdmin: user?.role === 'HR_ADMIN',
        login,
        register,
        logout,
      }}
    >
      {children}
    </AuthContext.Provider>
  );
}

export function useAuth() {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used inside AuthProvider');
  return ctx;
}
