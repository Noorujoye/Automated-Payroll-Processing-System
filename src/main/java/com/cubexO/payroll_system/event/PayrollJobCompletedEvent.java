package com.cubexO.payroll_system.event;

import com.cubexO.payroll_system.entity.PayrollJob.JobStatus;

import java.util.UUID;

public record PayrollJobCompletedEvent(
        UUID jobId,
        String payrollMonth,
        JobStatus status,
        int totalRows,
        int successCount,
        int failedCount,
        String errorSummary
) {
}