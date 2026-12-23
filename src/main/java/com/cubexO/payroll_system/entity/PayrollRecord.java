package com.cubexO.payroll_system.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(
        name = "payroll_records",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_employee_payroll_month",
                columnNames = {"employee_id", "payroll_month"}
        ),
        indexes = @Index(name = "idx_payroll_records_job_id_order_by_id", columnList = "job_id, id")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PayrollRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "payroll_record_seq")
    @SequenceGenerator(
            name = "payroll_record_seq",
            sequenceName = "payroll_record_id_seq",
            allocationSize = 250
    )
    private Long id;

    @Column(name = "job_id", nullable = false)
    private UUID jobId;

    @Column(name = "source_row_number")
    private Integer sourceRowNumber;

    @Column(name = "employee_id", nullable = false, length = 64)
    private String employeeId;

    @Column(name = "employee_name", nullable = false, length = 150)
    private String employeeName;

    @Column(name = "payroll_month", nullable = false, length = 7)
    private String payrollMonth;

    @Column(name = "monthly_salary", nullable = false, precision = 12, scale = 2)
    private BigDecimal monthlySalary;

    @Column(name = "working_days", nullable = false, precision = 5, scale = 2)
    private BigDecimal workingDays;

    @Column(name = "present_days", nullable = false, precision = 5, scale = 2)
    private BigDecimal presentDays;

    @Column(name = "bonus", nullable = false, precision = 12, scale = 2)
    private BigDecimal bonus;

    @Column(name = "net_salary", nullable = false, precision = 12, scale = 2)
    private BigDecimal netSalary;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void setCreatedAt() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
