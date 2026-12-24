package com.noorain.payroll.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.noorain.payroll.entity.PayrollJob;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PayrollJobRepository extends JpaRepository<PayrollJob, UUID> {

    Optional<PayrollJob> findByFileHash(String fileHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT j FROM PayrollJob j WHERE j.jobId = :jobId")
    Optional<PayrollJob> findByIdForUpdate(@Param("jobId") UUID jobId);

    @Query("SELECT COALESCE(j.cancelRequested, false) FROM PayrollJob j WHERE j.jobId = :jobId")
    Optional<Boolean> isCancelRequested(@Param("jobId") UUID jobId);

    @Transactional
    @Modifying
    @Query("""
            UPDATE PayrollJob j
               SET j.cancelRequested = true,
                   j.voidedBy = :actor,
                   j.voidedAt = :now,
                   j.errorSummary = :summary
             WHERE j.jobId = :jobId
            """)
    int markCancelRequested(
            @Param("jobId") UUID jobId,
            @Param("actor") String actor,
            @Param("now") LocalDateTime now,
            @Param("summary") String summary);

    List<PayrollJob> findByJobStatusIn(Collection<PayrollJob.JobStatus> statuses);

    Page<PayrollJob> findAllByOrderByCreatedAtDesc(Pageable pageable);

    Page<PayrollJob> findByPayrollMonthOrderByCreatedAtDesc(String payrollMonth, Pageable pageable);

    Page<PayrollJob> findByJobStatusOrderByCreatedAtDesc(PayrollJob.JobStatus jobStatus, Pageable pageable);

    Page<PayrollJob> findByPayrollMonthAndJobStatusOrderByCreatedAtDesc(
            String payrollMonth, PayrollJob.JobStatus jobStatus, Pageable pageable);
}
