package com.noorain.payroll.service.payroll;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import com.noorain.payroll.entity.PayrollJob;
import com.noorain.payroll.repository.PayrollJobRepository;
import com.noorain.payroll.service.payroll.PayrollStartupRecovery;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "payroll.recover-on-startup=true")
class PayrollStartupRecoveryTest {

    @Autowired
    private PayrollStartupRecovery startupRecovery;

    @Autowired
    private PayrollJobRepository jobRepository;

    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @BeforeEach
    void cleanDb() {
        jobRepository.deleteAllInBatch();
    }

    @Test
    void startupRecoveryIsAopProxiedForRealTransactionalExecution() {
        assertTrue(AopUtils.isAopProxy(startupRecovery),
                "PayrollStartupRecovery must be wrapped in a Spring AOP proxy so @Transactional actually applies");
    }

    @Test
    void marksInterruptedQueuedAndProcessingJobsAsFailedOnApplicationReadyEvent() {
        PayrollJob queued = seedJob("2026-01", PayrollJob.JobStatus.QUEUED);
        PayrollJob processing = seedJob("2026-02", PayrollJob.JobStatus.PROCESSING);
        PayrollJob completed = seedJob("2026-03", PayrollJob.JobStatus.COMPLETED);
        PayrollJob partial = seedJob("2026-04", PayrollJob.JobStatus.PARTIAL);

        // Publish ApplicationReadyEvent just as Spring Boot does once context & proxies
        // are ready
        applicationContext.publishEvent(new ApplicationReadyEvent(
                new SpringApplication(), new String[0], applicationContext, Duration.ofMillis(10)));

        PayrollJob recoveredQueued = jobRepository.findById(queued.getJobId()).orElseThrow();
        PayrollJob recoveredProcessing = jobRepository.findById(processing.getJobId()).orElseThrow();
        PayrollJob untouchedCompleted = jobRepository.findById(completed.getJobId()).orElseThrow();
        PayrollJob untouchedPartial = jobRepository.findById(partial.getJobId()).orElseThrow();

        assertEquals(PayrollJob.JobStatus.FAILED, recoveredQueued.getJobStatus());
        assertNotNull(recoveredQueued.getCompletedAt());
        assertTrue(recoveredQueued.getErrorSummary().contains("interrupted by server restart"));

        assertEquals(PayrollJob.JobStatus.FAILED, recoveredProcessing.getJobStatus());
        assertNotNull(recoveredProcessing.getCompletedAt());

        assertEquals(PayrollJob.JobStatus.COMPLETED, untouchedCompleted.getJobStatus());
        assertEquals(PayrollJob.JobStatus.PARTIAL, untouchedPartial.getJobStatus());
    }

    private PayrollJob seedJob(String month, PayrollJob.JobStatus status) {
        UUID id = UUID.randomUUID();
        return jobRepository.save(PayrollJob.builder()
                .jobId(id)
                .payrollMonth(month)
                .fileHash("hash-" + id)
                .filePath("target/test-uploads/" + id + ".csv")
                .jobStatus(status)
                .totalRows(10)
                .build());
    }
}
