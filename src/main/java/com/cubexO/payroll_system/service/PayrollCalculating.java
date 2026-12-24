package com.cubexO.payroll_system.service;

import java.math.BigDecimal;

public interface PayrollCalculating {
    BigDecimal calculateNetSalary(
            BigDecimal monthlySalary,
            BigDecimal workingDays,
            BigDecimal presentDays,
            BigDecimal bonus);
}
