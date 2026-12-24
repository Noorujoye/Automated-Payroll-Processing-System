package com.noorain.payroll.entity;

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
    private String fileHash; // SHA-256 (fileBytes + payroll_month)

    @Column(nullable = false)
    private String filePath;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private JobStatus jobStatus = JobStatus.QUEUED;

    @Column(name = "total_rows", nullable = false)
    @PositiveOrZero
    private int totalRows; // finalized at completion in single-pass mode

    @Column(name = "total_bytes")
    private Long totalBytes;

    @Column(name = "processed_bytes")
    private Long processedBytes;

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
    private LocalDateTime startedAt; // set when job is set to processing state

    @Column(nullable = true)
    private LocalDateTime completedAt;

    @Column(name = "created_by", length = 120)
    private String createdBy;

    @Column(name = "approved_by", length = 120)
    private String approvedBy;

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;

    @Column(name = "voided_by", length = 120)
    private String voidedBy;

    @Column(name = "voided_at")
    private LocalDateTime voidedAt;

    @Column(name = "cancel_requested")
    @Builder.Default
    private Boolean cancelRequested = Boolean.FALSE;

    public boolean isCancelRequested() {
        return Boolean.TRUE.equals(cancelRequested);
    }

    @PrePersist
    void ensureCreatedAt() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }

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