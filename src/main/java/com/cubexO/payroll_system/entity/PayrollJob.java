package com.cubexO.payroll_system.entity;

import jakarta.persistence.*;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "payroll_jobs")
@Setter
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PayrollJob {

    @Id
    private UUID jobId;

    @Version
    private Long version;

    @Column(nullable = false)
    private String payrollMonth;

    @Column(nullable = false, unique = true)
    private String fileHash; //SHA-256 (fileBytes + payroll_month)

    @Column(nullable = false)
    private String filePath;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private JobStatus jobStatus = JobStatus.QUEUED;

    @Column(name = "total_rows", nullable = false)
    @PositiveOrZero
    private int totalRows; // will know it after reading whole file

    @PositiveOrZero
    private int processedRows;

    @PositiveOrZero
    private int successCount;

    @PositiveOrZero
    private int failedCount;

    @Column(length = 1000)
    private String errorSummary;

    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(nullable = true)
    private LocalDateTime startedAt; //set when job is set to processing state

    @Column(nullable = true)
    private LocalDateTime completedAt;

    public enum JobStatus {
        QUEUED,
        PROCESSING,
        COMPLETED,
        PARTIAL,
        FAILED
    };

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private ApprovalStatus approvalStatus = ApprovalStatus.PENDING_APPROVAL;

    public enum ApprovalStatus {
        PENDING_APPROVAL,
        APPROVED,
        VOIDED
    }

}