package com.noorain.payroll.dto.payroll;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

public record PayrollJobSummaryResponse(
        UUID jobId,
        long processedEmployees,
        BigDecimal totalBaseSalary,
        BigDecimal totalBonusPaid,
        BigDecimal totalNetPayout,
        BigDecimal averageNetSalary) {
    public PayrollJobSummaryResponse(
            UUID jobId,
            Long processedEmployees,
            BigDecimal totalBaseSalary,
            BigDecimal totalBonusPaid,
            BigDecimal totalNetPayout,
            Double averageNetSalary) {
        this(
                jobId,
                processedEmployees != null ? processedEmployees : 0L,
                totalBaseSalary != null ? totalBaseSalary : BigDecimal.ZERO,
                totalBonusPaid != null ? totalBonusPaid : BigDecimal.ZERO,
                totalNetPayout != null ? totalNetPayout : BigDecimal.ZERO,
                averageNetSalary != null ? BigDecimal.valueOf(averageNetSalary).setScale(2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO);
    }
}
