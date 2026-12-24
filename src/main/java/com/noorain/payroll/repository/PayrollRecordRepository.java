package com.noorain.payroll.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.noorain.payroll.dto.payroll.PayrollJobSummaryResponse;
import com.noorain.payroll.dto.payroll.PayrollRecordDownloadRow;
import com.noorain.payroll.entity.PayrollRecord;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Repository
public interface PayrollRecordRepository extends JpaRepository<PayrollRecord, Long> {

    @Query("SELECT r.employeeId FROM PayrollRecord r WHERE r.payrollMonth = :payrollMonth AND r.employeeId IN :employeeIds")
    Set<String> findExistingEmployeeIds(@Param("payrollMonth") String payrollMonth,
            @Param("employeeIds") Collection<String> employeeIds);

    // For GET /v1/payroll/jobs/{job_id}/results (paginated)
    Page<PayrollRecord> findByJobIdOrderByIdAsc(UUID jobId, Pageable pageable);

    // For GET /v1/payroll/jobs/{job_id}/download
    @Query("""
                select new com.noorain.payroll.dto.payroll.PayrollRecordDownloadRow(
                        r.id,
                        r.employeeId,
                        r.employeeName,
                        r.payrollMonth,
                        r.monthlySalary,
                        r.workingDays,
                        r.presentDays,
                        r.bonus,
                        r.netSalary
                    )
                    from PayrollRecord r
                    where r.jobId = :jobId
                      and r.id > :lastId
                    order by r.id asc
            """)
    @Transactional(readOnly = true)
    List<PayrollRecordDownloadRow> findDownloadBatch(
            @Param("jobId") UUID jobId,
            @Param("lastId") Long lastId,
            Pageable pageable);

    @Query("""
                SELECT new com.noorain.payroll.dto.payroll.PayrollJobSummaryResponse(
                    :jobId,
                    COUNT(r),
                    SUM(r.monthlySalary),
                    SUM(r.bonus),
                    SUM(r.netSalary),
                    AVG(r.netSalary)
                )
                FROM PayrollRecord r
                WHERE r.jobId = :jobId
            """)
    PayrollJobSummaryResponse calculateJobSummary(@Param("jobId") UUID jobId);

    @Query("""
                SELECT r FROM PayrollRecord r
                WHERE r.jobId = :jobId
                  AND (LOWER(r.employeeId) LIKE LOWER(CONCAT('%', :search, '%'))
                       OR LOWER(r.employeeName) LIKE LOWER(CONCAT('%', :search, '%')))
                ORDER BY r.id ASC
            """)
    Page<PayrollRecord> searchByJobId(@Param("jobId") UUID jobId,
            @Param("search") String search,
            Pageable pageable);

    @Query("""
                SELECT CONCAT(r.employeeId, '|', r.payrollMonth)
                FROM PayrollRecord r
                WHERE r.jobId = :jobId AND r.employeeId IN :employeeIds
            """)
    Set<String> findSavedKeysForJob(@Param("jobId") UUID jobId,
            @Param("employeeIds") Collection<String> employeeIds);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM PayrollRecord r WHERE r.jobId = :jobId")
    int deleteByJobId(@Param("jobId") UUID jobId);
}
