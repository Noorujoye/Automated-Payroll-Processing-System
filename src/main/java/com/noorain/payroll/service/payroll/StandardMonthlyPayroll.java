package com.noorain.payroll.service.payroll;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Component
public class StandardMonthlyPayroll implements PayrollCalculating {
    @Override
    public BigDecimal calculateNetSalary(BigDecimal monthlySalary, BigDecimal workingDays, BigDecimal presentDays,
            BigDecimal bonus) {
        return monthlySalary
                .multiply(presentDays)
                .divide(workingDays, 10, RoundingMode.HALF_EVEN)
                .add(bonus)
                .setScale(2, RoundingMode.HALF_UP);
    }
}
