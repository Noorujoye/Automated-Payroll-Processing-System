export type UserRole = 'HR_ADMIN' | 'FINANCE_VIEWER';

export type JobStatus = 'QUEUED' | 'PROCESSING' | 'COMPLETED' | 'PARTIAL' | 'FAILED';

export type ApprovalStatus = 'PENDING_APPROVAL' | 'APPROVED' | 'VOIDED';

export type NotificationType = 'SUCCESS' | 'WARNING' | 'ERROR';

export interface ApiResponse<T> {
  success: boolean;
  message: string;
  data: T;
  timestamp: string;
}

export interface PageMeta {
  size: number;
  number: number;
  totalElements: number;
  totalPages: number;
}

export interface PagedModel<T> {
  content: T[];
  page: PageMeta;
}

export interface AuthUser {
  token: string;
  tokenType: string;
  expiresInMs: number;
  userId: string;
  email: string;
  fullName: string;
  role: UserRole;
}

export interface PayrollJob {
  jobId: string;
  payrollMonth: string;
  status: JobStatus;
  duplicate?: boolean;
  totalRows?: number;
  processedRows?: number;
  successCount?: number;
  failedCount?: number;
  progressPercentage?: number;
  downloadReady?: boolean;
  errorSummary?: string;
  createdAt?: string;
  startedAt?: string;
  completedAt?: string;
  durationMs?: number;
  rowsPerSecond?: number;
  approvalStatus: ApprovalStatus;
  createdBy?: string;
  approvedBy?: string;
  approvedAt?: string;
  voidedBy?: string;
  voidedAt?: string;
  cancelRequested?: boolean;
}

export interface PayrollJobSummary {
  jobId: string;
  processedEmployees: number;
  totalBaseSalary: number;
  totalBonusPaid: number;
  totalNetPayout: number;
  averageNetSalary: number;
}

export interface CalculatedRecord {
  employeeId: string;
  name: string;
  payrollMonth: string;
  monthlySalary: number;
  workingDays: number;
  presentDays: number;
  bonus: number;
  netSalary: number;
}

export interface RowError {
  rowNumber: number;
  employeeId: string | null;
  errorCode: string | null;
  errorMessage: string;
  rawRowData: string;
}

export interface PayrollJobResults {
  jobId: string;
  payrollMonth: string;
  status: JobStatus;
  totalRows: number;
  processedRows: number;
  successCount: number;
  failedCount: number;
  page: number;
  size: number;
  totalRecordPages: number;
  totalErrorPages: number;
  records: CalculatedRecord[];
  errors: RowError[];
}

export interface PayrollNotification {
  id: string;
  jobId: string;
  title: string;
  message: string;
  type: NotificationType;
  read: boolean;
  createdAt: string;
}
