package com.cubexO.payroll_system.repository;

import com.cubexO.payroll_system.entity.PayrollRowError;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface PayrollRowErrorRepository extends JpaRepository<PayrollRowError, Long> {

    Page<PayrollRowError> findByJobIdOrderByIdAsc(UUID jobId, Pageable pageable);

    Page<PayrollRowError> findByJobIdOrderByRowNumberAsc(UUID jobId, Pageable pageable);

    void deleteByJobId(UUID jobId);
}
