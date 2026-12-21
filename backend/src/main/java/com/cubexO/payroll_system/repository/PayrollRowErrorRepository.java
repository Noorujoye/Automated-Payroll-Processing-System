package com.cubexO.payroll_system.repository;

import com.cubexO.payroll_system.entity.PayrollRowError;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PayrollRowErrorRepository extends JpaRepository<PayrollRowError, Long> {

    Page<PayrollRowError> findByJobIdOrderByRowNumberAsc(UUID jobId, Pageable pageable);

    void deleteByJobId(UUID jobId);


    @Query("""
    SELECT e FROM PayrollRowError e
    WHERE e.jobId = :jobId AND e.id > :lastId
    ORDER BY e.id ASC
""")
    List<PayrollRowError> findErrorDownloadBatch(@Param("jobId") UUID jobId,
                                                 @Param("lastId") Long lastId,
                                                 Pageable pageable);

    @Query("""
    SELECT e FROM PayrollRowError e
    WHERE e.jobId = :jobId
      AND (LOWER(COALESCE(e.employeeId, '')) LIKE LOWER(CONCAT('%', :search, '%'))
           OR LOWER(e.errorMessage) LIKE LOWER(CONCAT('%', :search, '%')))
    ORDER BY e.rowNumber ASC
""")
    Page<PayrollRowError> searchByJobId(@Param("jobId") UUID jobId,
                                        @Param("search") String search,
                                        Pageable pageable);
}
