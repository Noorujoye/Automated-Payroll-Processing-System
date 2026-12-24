package com.noorain.payroll.service.payroll;

import java.math.BigDecimal;

public interface PayrollCalculating {
    BigDecimal calculateNetSalary(
            BigDecimal monthlySalary,
            BigDecimal workingDays,
            BigDecimal presentDays,
            BigDecimal bonus);
}
