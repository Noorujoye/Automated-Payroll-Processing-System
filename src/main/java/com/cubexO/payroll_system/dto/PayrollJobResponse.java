package com.cubexO.payroll_system.dto;

import com.cubexO.payroll_system.entity.PayrollJob;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.math.RoundingMode;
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
        LocalDateTime completedAt
) {
    // Factory 1: POST /v1/payroll/upload
    public static PayrollJobResponse forUpload(PayrollJob job, boolean duplicate) {
        return new PayrollJobResponse(
                job.getJobId(),
                job.getPayrollMonth(),
                job.getJobStatus(),
                duplicate,
                null, null, null, null, null, null, null, null, null
        );
    }

    // Factory 2: GET /v1/payroll/jobs/{job_id}
    public static PayrollJobResponse forStatus(PayrollJob job) {
        int total = job.getTotalRows();
        double progress = total == 0
                ? 0.0
                : BigDecimal.valueOf(job.getProcessedRows())
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP)
                .doubleValue();

        boolean downloadReady = (job.getJobStatus() == PayrollJob.JobStatus.COMPLETED
                || job.getJobStatus() == PayrollJob.JobStatus.PARTIAL)
                && job.getSuccessCount() > 0;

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
                job.getCompletedAt()
        );
    }
}