package com.cubexO.payroll_system.service;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;

public interface PayrollCalculating {
    BigDecimal calculateNetSalary(
            BigDecimal monthlySalary,
            BigDecimal workingDays,
            BigDecimal presentDays,
            BigDecimal bonus
    );
}
