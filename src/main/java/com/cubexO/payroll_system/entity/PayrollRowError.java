package com.cubexO.payroll_system.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "payroll_row_errors",
        uniqueConstraints = @UniqueConstraint(name = "uk_payroll_row_errors_job_row",
        columnNames = {"job_id", "row_number"}),

        indexes = @Index(name = "idx_payroll_row_errors_job_id_id", columnList = "job_id, id")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PayrollRowError {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "payroll_row_error_seq")
    @SequenceGenerator(
            name = "payroll_row_error_seq",
            sequenceName = "payroll_row_error_id_seq",
            allocationSize = 250
    )
    private Long id;


    @Column(name = "job_id", nullable = false)
    private UUID jobId;

    @Column(name = "row_number", nullable = false)
    private int rowNumber;

    @Column(name = "employee_id", nullable = true, length = 64)
    private String employeeId;

    @Column(name = "error_code", length = 50)
    private String errorCode;

    @Column(name = "error_message", nullable = false, length = 500)
    private String errorMessage;

    @Column(name = "row_raw_data", length = 2000)
    private String rawRowData;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt; //error's saved time

    @PrePersist
    void setCreatedAt() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
