package com.noorain.payroll.event;

import java.util.UUID;

import com.noorain.payroll.entity.PayrollJob.JobStatus;

public record PayrollJobCompletedEvent(
                UUID jobId,
                String payrollMonth,
                JobStatus status,
                int totalRows,
                int successCount,
                int failedCount,
                String errorSummary) {
}