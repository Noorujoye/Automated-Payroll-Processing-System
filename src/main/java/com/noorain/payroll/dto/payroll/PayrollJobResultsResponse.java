package com.noorain.payroll.dto.payroll;

import org.springframework.data.domain.Page;

import com.noorain.payroll.entity.PayrollJob;
import com.noorain.payroll.entity.PayrollRecord;
import com.noorain.payroll.entity.PayrollRowError;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record PayrollJobResultsResponse(
                UUID jobId,
                String payrollMonth,
                PayrollJob.JobStatus status,
                int totalRows,
                int processedRows,
                int successCount,
                int failedCount,
                int page,
                int size,
                long totalRecordPages,
                long totalErrorPages,
                List<CalculatedRecordDto> records,
                List<RowErrorDto> errors) {
        public record CalculatedRecordDto(
                        String employeeId,
                        String name,
                        String payrollMonth,
                        BigDecimal monthlySalary,
                        BigDecimal workingDays,
                        BigDecimal presentDays,
                        BigDecimal bonus,
                        BigDecimal netSalary) {
                public static CalculatedRecordDto from(PayrollRecord r) {
                        return new CalculatedRecordDto(
                                        r.getEmployeeId(),
                                        r.getEmployeeName(),
                                        r.getPayrollMonth(),
                                        r.getMonthlySalary(),
                                        r.getWorkingDays(),
                                        r.getPresentDays(),
                                        r.getBonus(),
                                        r.getNetSalary());
                }
        }

        public record RowErrorDto(
                        int rowNumber,
                        String employeeId,
                        String errorCode,
                        String errorMessage,
                        String rawRowData) {
                public static RowErrorDto from(PayrollRowError e) {
                        return new RowErrorDto(
                                        e.getRowNumber(),
                                        e.getEmployeeId(),
                                        e.getErrorCode(),
                                        e.getErrorMessage(),
                                        e.getRawRowData());
                }
        }

        public static PayrollJobResultsResponse of(
                        PayrollJob job,
                        Page<PayrollRecord> recordPage,
                        Page<PayrollRowError> errorPage) {

                return new PayrollJobResultsResponse(
                                job.getJobId(),
                                job.getPayrollMonth(),
                                job.getJobStatus(),
                                job.getTotalRows(),
                                job.getProcessedRows(),
                                job.getSuccessCount(),
                                job.getFailedCount(),
                                recordPage.getNumber(),
                                recordPage.getSize(),
                                recordPage.getTotalPages(),
                                errorPage.getTotalPages(),
                                recordPage.getContent().stream().map(CalculatedRecordDto::from).toList(),
                                errorPage.getContent().stream().map(RowErrorDto::from).toList());
        }
}
