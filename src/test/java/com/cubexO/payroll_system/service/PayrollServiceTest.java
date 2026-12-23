package com.cubexO.payroll_system.service;

import com.cubexO.payroll_system.dto.PayrollJobResponse;
import com.cubexO.payroll_system.entity.PayrollJob;
import com.cubexO.payroll_system.repository.PayrollJobRepository;
import com.cubexO.payroll_system.repository.PayrollRecordRepository;
import com.cubexO.payroll_system.repository.PayrollRowErrorRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.charset.StandardCharsets;
import java.time.YearMonth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest
@ActiveProfiles("test")
class PayrollServiceTest {

    @Autowired
    private PayrollService payrollService;

    @Autowired
    private PayrollJobRepository jobRepository;

    @Autowired
    private PayrollRecordRepository recordRepository;

    @Autowired
    private PayrollRowErrorRepository errorRepository;

    @MockitoBean
    private PayrollWorkerService workerService;

    @BeforeEach
    void cleanDb() {
        errorRepository.deleteAll();
        recordRepository.deleteAll();
        jobRepository.deleteAll();
    }

    @Test
    void duplicateUploadReturnsExistingJobWithoutSpawningSecondWorker() {
        String csv = """
                employee_id,name,monthly_salary,working_days,present_days,bonus
                E101,Rahul,60000,22,20,5000
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "march.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)
        );

        PayrollJobResponse first = payrollService.initiatePayrollUpload(file, YearMonth.of(2026, 3));
        PayrollJobResponse second = payrollService.initiatePayrollUpload(file, YearMonth.of(2026, 3));

        assertFalse(first.duplicate());
        assertTrue(second.duplicate());
        assertEquals(first.jobId(), second.jobId());
        verify(workerService, times(1)).processPayrollFile(any(), any(), any());
    }

    @Test
    void retryFailedJobQueuesWorkerSafely() {
        String csv = """
                employee_id,name,monthly_salary,working_days,present_days,bonus
                E102,Priya,80000,22,22,10000
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "april.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)
        );

        PayrollJobResponse upload = payrollService.initiatePayrollUpload(file, YearMonth.of(2026, 4));
        PayrollJob job = jobRepository.findById(upload.jobId()).orElseThrow();
        job.setJobStatus(PayrollJob.JobStatus.FAILED);
        jobRepository.save(job);

        PayrollJobResponse retried = payrollService.retryJob(upload.jobId());
        assertEquals(PayrollJob.JobStatus.QUEUED, retried.status());
        verify(workerService, times(2)).processPayrollFile(any(), any(), any());
    }
}
