package com.cubexO.payroll_system.service;

import com.cubexO.payroll_system.entity.PayrollJob;
import com.cubexO.payroll_system.repository.PayrollJobRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Component
@Slf4j
@RequiredArgsConstructor
public class PayrollStartupRecovery {

    private final PayrollJobRepository jobRepository;

    @Value("${payroll.recover-on-startup:true}")
    private boolean recoverOnStartup;

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public int recoverInterruptedJobsOnStartup() {
        if (!recoverOnStartup) {
            return 0;
        }

        List<PayrollJob> interrupted = jobRepository.findByJobStatusIn(
                List.of(PayrollJob.JobStatus.PROCESSING, PayrollJob.JobStatus.QUEUED)
        );
        if (interrupted.isEmpty()) {
            return 0;
        }

        LocalDateTime now = LocalDateTime.now();
        for (PayrollJob job : interrupted) {
            job.setJobStatus(PayrollJob.JobStatus.FAILED);
            job.setErrorSummary("Job interrupted by server restart. Safe to retry without duplicating saved records.");
            job.setCompletedAt(now);
        }
        jobRepository.saveAll(interrupted);
        log.warn("Recovered {} interrupted payroll job(s) on startup.", interrupted.size());
        return interrupted.size();
    }
}
