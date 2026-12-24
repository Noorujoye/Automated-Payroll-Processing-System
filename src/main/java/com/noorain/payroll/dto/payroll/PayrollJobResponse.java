package com.noorain.payroll.dto.payroll;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.noorain.payroll.entity.PayrollJob;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PayrollJobResponse(
        UUID jobId,
        String payrollMonth,
        PayrollJob.JobStatus status,
        Boolean duplicate,
        Integer totalRows,
        Integer processedRows,
        Integer successCount,
        Integer failedCount,
        Double progressPercentage,
        Boolean downloadReady,
        String errorSummary,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime completedAt,
        Long durationMs,
        Double rowsPerSecond,
        PayrollJob.ApprovalStatus approvalStatus,
        String createdBy,
        String approvedBy,
        LocalDateTime approvedAt,
        String voidedBy,
        LocalDateTime voidedAt,
        Boolean cancelRequested) {
    // Factory 1: POST /v1/payroll/upload
    public static PayrollJobResponse forUpload(PayrollJob job, boolean duplicate) {
        return new PayrollJobResponse(
                job.getJobId(),
                job.getPayrollMonth(),
                job.getJobStatus(),
                duplicate,
                null, null, null, null, null, null, null, null, null, null, null, null,
                job.getApprovalStatus(),
                job.getCreatedBy(),
                null, null, null, null,
                job.isCancelRequested());
    }

    // Factory 2: GET /v1/payroll/jobs/{job_id}
    public static PayrollJobResponse forStatus(PayrollJob job) {
        int total = job.getTotalRows();
        double progress;
        if (total > 0) {
            progress = BigDecimal.valueOf(job.getProcessedRows())
                    .multiply(BigDecimal.valueOf(100))
                    .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP)
                    .doubleValue();
        } else if (job.getJobStatus() == PayrollJob.JobStatus.PROCESSING
                && job.getTotalBytes() != null
                && job.getTotalBytes() > 0
                && job.getProcessedBytes() != null) {
            double rawPct = (job.getProcessedBytes() * 100.0) / job.getTotalBytes();
            progress = BigDecimal.valueOf(Math.min(99.90, rawPct))
                    .setScale(2, RoundingMode.HALF_UP)
                    .doubleValue();
        } else {
            progress = 0.0;
        }

        boolean downloadReady = (job.getJobStatus() == PayrollJob.JobStatus.COMPLETED
                || job.getJobStatus() == PayrollJob.JobStatus.PARTIAL)
                && job.getSuccessCount() > 0
                && job.getApprovalStatus() != PayrollJob.ApprovalStatus.VOIDED;

        Long durationMs = null;
        Double rowsPerSecond = null;

        if (job.getStartedAt() != null && job.getCompletedAt() != null) {
            durationMs = Duration.between(job.getStartedAt(), job.getCompletedAt()).toMillis();

            if (durationMs > 0 && total > 0) {
                rowsPerSecond = BigDecimal.valueOf(total * 1000.0 / durationMs)
                        .setScale(2, RoundingMode.HALF_UP)
                        .doubleValue();
            }
        }
        return new PayrollJobResponse(
                job.getJobId(),
                job.getPayrollMonth(),
                job.getJobStatus(),
                null,
                total,
                job.getProcessedRows(),
                job.getSuccessCount(),
                job.getFailedCount(),
                progress,
                downloadReady,
                job.getErrorSummary(),
                job.getCreatedAt(),
                job.getStartedAt(),
                job.getCompletedAt(),
                durationMs,
                rowsPerSecond,
                job.getApprovalStatus(),
                job.getCreatedBy(),
                job.getApprovedBy(),
                job.getApprovedAt(),
                job.getVoidedBy(),
                job.getVoidedAt(),
                job.isCancelRequested());
    }
}
