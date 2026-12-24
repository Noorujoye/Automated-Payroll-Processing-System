package com.noorain.payroll.dto.payroll;

import java.math.BigDecimal;

public record PayrollRecordDownloadRow(
                Long id,
                String employeeId,
                String employeeName,
                String payrollMonth,
                BigDecimal monthlySalary,
                BigDecimal workingDays,
                BigDecimal presentDays,
                BigDecimal bonus,
                BigDecimal netSalary) {

}
