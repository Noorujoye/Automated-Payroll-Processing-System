import type {
  ApiResponse,
  AuthUser,
  JobStatus,
  PagedModel,
  PayrollJob,
  PayrollJobResults,
  PayrollJobSummary,
  PayrollNotification,
  UserRole,
} from '../types/api';

const API_BASE = (import.meta.env.VITE_API_BASE_URL ?? '').replace(/\/$/, '');

export class ApiError extends Error {
  status: number;

  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

let unauthorizedHandler: (() => void) | null = null;

export function setUnauthorizedHandler(handler: () => void) {
  unauthorizedHandler = handler;
}

function getToken(): string | null {
  const raw = localStorage.getItem('payroll_auth_session');
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw) as AuthUser;
    return parsed.token ?? null;
  } catch {
    return null;
  }
}

async function request<T>(path: string, init: RequestInit = {}): Promise<ApiResponse<T>> {
  const headers = new Headers(init.headers);
  const token = getToken();
  if (token && !headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${token}`);
  }
  if (!(init.body instanceof FormData) && init.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }

  const res = await fetch(`${API_BASE}${path}`, {
    ...init,
    headers,
  });

  if (res.status === 401 && unauthorizedHandler && !path.startsWith('/v1/auth/')) {
    unauthorizedHandler();
  }

  let payload: ApiResponse<T> | null = null;
  try {
    payload = (await res.json()) as ApiResponse<T>;
  } catch {
    payload = null;
  }

  if (!res.ok || !payload?.success) {
    const msg = payload?.message || `Request failed with HTTP ${res.status}`;
    throw new ApiError(msg, res.status);
  }

  return payload;
}

export const authApi = {
  login(email: string, password: string) {
    return request<AuthUser>('/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ email, password }),
    });
  },
  register(email: string, fullName: string, password: string) {
    return request<AuthUser>('/v1/auth/register', {
      method: 'POST',
      body: JSON.stringify({ email, fullName, password }),
    });
  },
  createUser(email: string, fullName: string, password: string, role: UserRole) {
    return request<AuthUser>('/v1/admin/users', {
      method: 'POST',
      body: JSON.stringify({ email, fullName, password, role }),
    });
  },
};

export const payrollApi = {
  listJobs(params: { payrollMonth?: string; status?: JobStatus | ''; page?: number; size?: number }) {
    const search = new URLSearchParams();
    if (params.payrollMonth) search.set('payroll_month', params.payrollMonth);
    if (params.status) search.set('status', params.status);
    search.set('page', String(params.page ?? 0));
    search.set('size', String(params.size ?? 15));
    return request<PagedModel<PayrollJob>>(`/v1/payroll/jobs?${search.toString()}`);
  },

  uploadCsv(file: File, payrollMonth?: string) {
    const formData = new FormData();
    formData.append('file', file);
    if (payrollMonth) {
      formData.append('payroll_month', payrollMonth);
    }
    return request<PayrollJob>('/v1/payroll/upload', {
      method: 'POST',
      body: formData,
    });
  },

  getJobStatus(jobId: string) {
    return request<PayrollJob>(`/v1/payroll/jobs/${jobId}`);
  },

  getJobSummary(jobId: string) {
    return request<PayrollJobSummary>(`/v1/payroll/jobs/${jobId}/summary`);
  },

  getJobResults(jobId: string, params: { search?: string; page?: number; size?: number }) {
    const qs = new URLSearchParams();
    if (params.search) qs.set('search', params.search);
    qs.set('page', String(params.page ?? 0));
    qs.set('size', String(params.size ?? 25));
    return request<PayrollJobResults>(`/v1/payroll/jobs/${jobId}/results?${qs.toString()}`);
  },

  retryJob(jobId: string) {
    return request<PayrollJob>(`/v1/payroll/jobs/${jobId}/retry`, { method: 'POST' });
  },

  approveJob(jobId: string) {
    return request<PayrollJob>(`/v1/payroll/jobs/${jobId}/approve`, { method: 'POST' });
  },

  voidJob(jobId: string) {
    return request<PayrollJob>(`/v1/payroll/jobs/${jobId}/void`, { method: 'POST' });
  },

  cancelJob(jobId: string) {
    return request<PayrollJob>(`/v1/payroll/jobs/${jobId}/cancel`, { method: 'POST' });
  },

  async downloadCsv(jobId: string, kind: 'results' | 'errors') {
    const token = getToken();
    const path =
      kind === 'results'
        ? `/v1/payroll/jobs/${jobId}/download`
        : `/v1/payroll/jobs/${jobId}/errors/download`;

    const res = await fetch(`${API_BASE}${path}`, {
      headers: token ? { Authorization: `Bearer ${token}` } : {},
    });

    if (res.status === 401 && unauthorizedHandler) {
      unauthorizedHandler();
    }

    if (!res.ok) {
      let msg = `Download failed (HTTP ${res.status})`;
      try {
        const body = (await res.json()) as ApiResponse<unknown>;
        if (body?.message) msg = body.message;
      } catch {
        // Non-JSON error
      }
      throw new ApiError(msg, res.status);
    }

    const blob = await res.blob();
    const disposition = res.headers.get('Content-Disposition') ?? '';
    const match = disposition.match(/filename="?([^"]+)"?/i);
    const filename =
      match?.[1] ?? (kind === 'results' ? `payroll-${jobId}.csv` : `payroll-errors-${jobId}.csv`);

    const url = URL.createObjectURL(blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = filename;
    document.body.appendChild(anchor);
    anchor.click();
    anchor.remove();
    URL.revokeObjectURL(url);
  },

  /**
   * Streams SSE updates using fetch() + ReadableStream so Authorization: Bearer
   * works natively in browsers (unlike window.EventSource).
   */
  streamJobProgress(
    jobId: string,
    onSnapshot: (snapshot: PayrollJob) => void,
    onError?: (err: Error) => void,
  ): () => void {
    const controller = new AbortController();
    const token = getToken();

    (async () => {
      try {
        const res = await fetch(`${API_BASE}/v1/payroll/jobs/${jobId}/stream`, {
          headers: {
            Accept: 'text/event-stream',
            ...(token ? { Authorization: `Bearer ${token}` } : {}),
          },
          signal: controller.signal,
        });

        if (!res.ok || !res.body) {
          throw new ApiError(`SSE connection failed (HTTP ${res.status})`, res.status);
        }

        const reader = res.body.getReader();
        const decoder = new TextDecoder();
        let buffer = '';

        while (true) {
          const { value, done } = await reader.read();
          if (done) break;
          buffer += decoder.decode(value, { stream: true });

          const events = buffer.split(/\r?\n\r?\n/);
          buffer = events.pop() ?? '';

          for (const rawEvent of events) {
            const dataLines = rawEvent
              .split(/\r?\n/)
              .filter((line) => line.startsWith('data:'))
              .map((line) => line.slice(5).trim());

            if (dataLines.length === 0) continue;
            const snapshot = JSON.parse(dataLines.join('\n')) as PayrollJob;
            onSnapshot(snapshot);
          }
        }
      } catch (err) {
        if (controller.signal.aborted) return;
        onError?.(err instanceof Error ? err : new Error('Progress stream closed'));
      }
    })();

    return () => controller.abort();
  },
};

export const notificationApi = {
  list(page = 0, size = 20) {
    return request<PagedModel<PayrollNotification>>(`/v1/notifications?page=${page}&size=${size}`);
  },
  unreadCount() {
    return request<{ unreadCount: number }>('/v1/notifications/unread-count');
  },
  markRead(id: string) {
    return request<PayrollNotification>(`/v1/notifications/${id}/read`, { method: 'POST' });
  },
  markAllRead() {
    return request<{ updated: number }>('/v1/notifications/read-all', { method: 'POST' });
  },
};
