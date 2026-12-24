package com.noorain.payroll.service.payroll;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import com.noorain.payroll.dto.payroll.PayrollJobResponse;
import com.noorain.payroll.entity.PayrollJob;
import com.noorain.payroll.entity.PayrollRecord;
import com.noorain.payroll.entity.PayrollRowError;
import com.noorain.payroll.repository.PayrollJobRepository;
import com.noorain.payroll.repository.PayrollRecordRepository;
import com.noorain.payroll.repository.PayrollRowErrorRepository;
import com.noorain.payroll.service.payroll.PayrollService;
import com.noorain.payroll.service.payroll.PayrollWorkerService;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class PayrollServiceTest {

    @Autowired
    private PayrollService payrollService;

    @Autowired
    private PayrollJobRepository jobRepository;

    @Autowired
    private PayrollRecordRepository recordRepository;

    @Autowired
    private PayrollRowErrorRepository errorRepository;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Value("${payroll.upload-dir}")
    private String uploadDir;

    @MockitoBean
    private PayrollWorkerService workerService;

    @BeforeEach
    void cleanDbAndUploads() throws IOException {
        errorRepository.deleteAllInBatch();
        recordRepository.deleteAllInBatch();
        jobRepository.deleteAllInBatch();
        Path uploadPath = Path.of(uploadDir);
        if (Files.exists(uploadPath)) {
            try (Stream<Path> files = Files.list(uploadPath)) {
                files.forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                    }
                });
            }
        }
    }

    @Test
    void duplicateUploadReturnsExistingJobWithoutSpawningSecondWorker() {
        String csv = """
                employee_id,name,monthly_salary,working_days,present_days,bonus
                E101,Rahul,60000,22,20,5000
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "march.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        PayrollJobResponse first = payrollService.initiatePayrollUpload(file, YearMonth.of(2026, 3));
        PayrollJobResponse second = payrollService.initiatePayrollUpload(file, YearMonth.of(2026, 3));

        assertFalse(first.duplicate());
        assertTrue(second.duplicate());
        assertEquals(first.jobId(), second.jobId());
        verify(workerService, times(1)).processPayrollFile(any(), any(), any());
    }

    @Test
    void retryFailedJobClearsOldErrorsInBulkAndPreservesRecords() {
        String csv = """
                employee_id,name,monthly_salary,working_days,present_days,bonus
                E102,Priya,80000,22,22,10000
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "april.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        PayrollJobResponse upload = payrollService.initiatePayrollUpload(file, YearMonth.of(2026, 4));
        UUID jobId = upload.jobId();
        PayrollJob job = jobRepository.findById(jobId).orElseThrow();
        job.setJobStatus(PayrollJob.JobStatus.PARTIAL);
        jobRepository.save(job);

        seedRecords(jobId, "2026-04", 5);
        seedErrors(jobId, 20);

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        PayrollJobResponse retried = payrollService.retryJob(jobId);

        assertEquals(PayrollJob.JobStatus.QUEUED, retried.status());
        // Bulk delete must NOT load or delete row-error entities one by one
        assertEquals(0, stats.getEntityDeleteCount());
        assertEquals(0,
                errorRepository.findByJobIdOrderByRowNumberAsc(jobId, PageRequest.of(0, 10)).getTotalElements());
        // Valid records from earlier partial attempt stay preserved for idempotent
        // retry
        assertEquals(5, recordRepository.findByJobIdOrderByIdAsc(jobId, PageRequest.of(0, 10)).getTotalElements());
        verify(workerService, times(2)).processPayrollFile(any(), any(), any());
    }

    @Test
    void voidJobUsesBulkDeleteWithoutLoadingEntitiesAndAllowsReupload() {
        String csv = """
                employee_id,name,monthly_salary,working_days,present_days,bonus
                E201,Aman,70000,22,22,2000
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "may.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        PayrollJobResponse targetUpload = payrollService.initiatePayrollUpload(file, YearMonth.of(2026, 5));
        UUID targetJobId = targetUpload.jobId();
        PayrollJob targetJob = jobRepository.findById(targetJobId).orElseThrow();
        targetJob.setJobStatus(PayrollJob.JobStatus.PARTIAL);
        targetJob.setSuccessCount(300);
        targetJob.setFailedCount(50);
        jobRepository.save(targetJob);

        // Seed another job whose rows MUST NOT be deleted
        UUID otherJobId = UUID.randomUUID();
        jobRepository.save(PayrollJob.builder()
                .jobId(otherJobId)
                .payrollMonth("2026-06")
                .fileHash("other-hash-" + otherJobId)
                .filePath("uploads/payroll/other.csv")
                .jobStatus(PayrollJob.JobStatus.COMPLETED)
                .totalRows(3)
                .successCount(3)
                .build());

        seedRecords(targetJobId, "2026-05", 300);
        seedErrors(targetJobId, 50);
        seedRecords(otherJobId, "2026-06", 3);
        seedErrors(otherJobId, 2);

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        PayrollJobResponse voided = payrollService.voidJob(targetJobId);

        assertEquals(PayrollJob.ApprovalStatus.VOIDED, voided.approvalStatus());
        assertFalse(Boolean.TRUE.equals(voided.downloadReady()));

        // Key proof: 350 child rows were deleted via 2 bulk JPQL DELETEs, 0 entity
        // deletes/loads
        assertEquals(0, stats.getEntityDeleteCount());
        assertEquals(0,
                recordRepository.findByJobIdOrderByIdAsc(targetJobId, PageRequest.of(0, 10)).getTotalElements());
        assertEquals(0,
                errorRepository.findByJobIdOrderByRowNumberAsc(targetJobId, PageRequest.of(0, 10)).getTotalElements());

        // Unrelated job's records and errors remain untouched
        assertEquals(3, recordRepository.findByJobIdOrderByIdAsc(otherJobId, PageRequest.of(0, 10)).getTotalElements());
        assertEquals(2,
                errorRepository.findByJobIdOrderByRowNumberAsc(otherJobId, PageRequest.of(0, 10)).getTotalElements());

        // Re-uploading the exact same CSV is now allowed as a fresh non-duplicate job
        PayrollJobResponse reupload = payrollService.initiatePayrollUpload(file, YearMonth.of(2026, 5));
        assertFalse(reupload.duplicate());
        assertNotEquals(targetJobId, reupload.jobId());
    }

    @Test
    void voidJobRejectsApprovedOrProcessingJobs() {
        UUID approvedJobId = UUID.randomUUID();
        jobRepository.save(PayrollJob.builder()
                .jobId(approvedJobId)
                .payrollMonth("2026-07")
                .fileHash("approved-hash-" + approvedJobId)
                .filePath("uploads/payroll/approved.csv")
                .jobStatus(PayrollJob.JobStatus.COMPLETED)
                .approvalStatus(PayrollJob.ApprovalStatus.APPROVED)
                .totalRows(1)
                .successCount(1)
                .build());

        assertThrows(IllegalStateException.class, () -> payrollService.voidJob(approvedJobId));

        UUID processingJobId = UUID.randomUUID();
        jobRepository.save(PayrollJob.builder()
                .jobId(processingJobId)
                .payrollMonth("2026-08")
                .fileHash("processing-hash-" + processingJobId)
                .filePath("uploads/payroll/processing.csv")
                .jobStatus(PayrollJob.JobStatus.PROCESSING)
                .totalRows(1)
                .build());

        assertThrows(IllegalStateException.class, () -> payrollService.voidJob(processingJobId));
    }

    @Test
    void cancelJobVoidsQueuedRunsAndSignalsProcessingRuns() {
        UUID queuedId = UUID.randomUUID();
        jobRepository.save(PayrollJob.builder()
                .jobId(queuedId)
                .payrollMonth("2026-11")
                .fileHash("hash-queued-" + queuedId)
                .filePath("/tmp/queued.csv")
                .jobStatus(PayrollJob.JobStatus.QUEUED)
                .totalRows(0)
                .build());

        PayrollJobResponse cancelledQueued = payrollService.cancelJob(queuedId);
        assertEquals(PayrollJob.JobStatus.FAILED, cancelledQueued.status());
        assertEquals(PayrollJob.ApprovalStatus.VOIDED, cancelledQueued.approvalStatus());
        assertTrue(Boolean.TRUE.equals(cancelledQueued.cancelRequested()));

        PayrollJob reloaded = jobRepository.findById(queuedId).orElseThrow();
        assertTrue(reloaded.getFileHash().contains("_CANCELLED_"));

        UUID processingId = UUID.randomUUID();
        jobRepository.save(PayrollJob.builder()
                .jobId(processingId)
                .payrollMonth("2026-11")
                .fileHash("hash-proc-" + processingId)
                .filePath("/tmp/proc.csv")
                .jobStatus(PayrollJob.JobStatus.PROCESSING)
                .totalRows(500)
                .build());

        PayrollJobResponse signalledProcessing = payrollService.cancelJob(processingId);
        assertTrue(Boolean.TRUE.equals(signalledProcessing.cancelRequested()));
        verify(workerService).requestCancellation(processingId);

        UUID completedId = UUID.randomUUID();
        jobRepository.save(PayrollJob.builder()
                .jobId(completedId)
                .payrollMonth("2026-11")
                .fileHash("hash-done-" + completedId)
                .filePath("/tmp/done.csv")
                .jobStatus(PayrollJob.JobStatus.COMPLETED)
                .totalRows(1)
                .build());

        assertThrows(IllegalStateException.class, () -> payrollService.cancelJob(completedId));
    }

    @Test
    void singlePassUploadReadsMultipartStreamExactlyOnceAndCleansStagingFiles() throws IOException {
        String csv = """
                employee_id,name,monthly_salary,working_days,present_days,bonus,payroll_month
                E301,Sana,60000,22,22,2500,2026-10
                """;
        AtomicInteger streamOpenCount = new AtomicInteger(0);
        MultipartFile singleUseUpload = singlePassMultipartFile("oct.csv", csv, streamOpenCount);

        PayrollJobResponse first = payrollService.initiatePayrollUpload(singleUseUpload, null);
        assertFalse(first.duplicate());
        assertEquals("2026-10", first.payrollMonth());
        assertEquals(1, streamOpenCount.get(), "Upload stream must be read exactly once");

        PayrollJob savedJob = jobRepository.findById(first.jobId()).orElseThrow();
        assertEquals(csv, Files.readString(Path.of(savedJob.getFilePath()), StandardCharsets.UTF_8));

        // Duplicate upload also reads stream once and leaves no staging file behind
        AtomicInteger dupStreamCount = new AtomicInteger(0);
        PayrollJobResponse second = payrollService.initiatePayrollUpload(
                singlePassMultipartFile("oct.csv", csv, dupStreamCount), YearMonth.of(2026, 10));
        assertTrue(second.duplicate());
        assertEquals(first.jobId(), second.jobId());
        assertEquals(1, dupStreamCount.get());

        // Invalid header upload deletes staging file on failure
        AtomicInteger badStreamCount = new AtomicInteger(0);
        MultipartFile missingColCsv = singlePassMultipartFile(
                "bad.csv", "employee_id,name\nE1,Bad\n", badStreamCount);
        assertThrows(IllegalArgumentException.class,
                () -> payrollService.initiatePayrollUpload(missingColCsv, YearMonth.of(2026, 10)));
        assertEquals(1, badStreamCount.get());

        try (Stream<Path> files = Files.list(Path.of(uploadDir))) {
            assertTrue(files.noneMatch(p -> p.getFileName().toString().startsWith(".staging-")),
                    "No orphan staging files should remain");
        }
    }

    @Test
    void bulkDeleteClearsPersistenceContextSoSameTransactionReadsAreFresh() {
        UUID jobId = UUID.randomUUID();
        seedRecords(jobId, "2026-09", 5);

        transactionTemplate.executeWithoutResult(status -> {
            // Load records into L1 PersistenceContext BEFORE bulk delete
            var before = recordRepository.findByJobIdOrderByIdAsc(jobId, PageRequest.of(0, 10));
            assertEquals(5, before.getTotalElements());

            int deleted = recordRepository.deleteByJobId(jobId);
            assertEquals(5, deleted);

            // Must return 0 (clearAutomatically=true evicted stale L1 cache)
            var after = recordRepository.findByJobIdOrderByIdAsc(jobId, PageRequest.of(0, 10));
            assertEquals(0, after.getTotalElements());
        });
    }

    private void seedRecords(UUID jobId, String month, int count) {
        List<PayrollRecord> batch = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            batch.add(PayrollRecord.builder()
                    .jobId(jobId)
                    .sourceRowNumber(i)
                    .employeeId("EMP-" + jobId.toString().substring(0, 6) + "-" + i)
                    .employeeName("Employee " + i)
                    .payrollMonth(month)
                    .monthlySalary(new BigDecimal("50000.00"))
                    .workingDays(new BigDecimal("22.00"))
                    .presentDays(new BigDecimal("22.00"))
                    .bonus(new BigDecimal("1000.00"))
                    .netSalary(new BigDecimal("51000.00"))
                    .build());
        }
        recordRepository.saveAll(batch);
    }

    private void seedErrors(UUID jobId, int count) {
        List<PayrollRowError> batch = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            batch.add(PayrollRowError.builder()
                    .jobId(jobId)
                    .rowNumber(i)
                    .employeeId("ERR-" + i)
                    .errorMessage("Sample validation failure")
                    .rawRowData("ERR-" + i + ",Bad,0,0,0,0")
                    .build());
        }
        errorRepository.saveAll(batch);
    }

    private MultipartFile singlePassMultipartFile(String filename, String content, AtomicInteger openCounter) {
        MockMultipartFile delegate = new MockMultipartFile(
                "file", filename, "text/csv", content.getBytes(StandardCharsets.UTF_8));
        return new MultipartFile() {
            @Override
            public String getName() {
                return delegate.getName();
            }

            @Override
            public String getOriginalFilename() {
                return delegate.getOriginalFilename();
            }

            @Override
            public String getContentType() {
                return delegate.getContentType();
            }

            @Override
            public boolean isEmpty() {
                return delegate.isEmpty();
            }

            @Override
            public long getSize() {
                return delegate.getSize();
            }

            @Override
            public byte[] getBytes() throws IOException {
                throw new AssertionError("getBytes() should not be buffered in memory");
            }

            @Override
            public InputStream getInputStream() throws IOException {
                if (openCounter.incrementAndGet() > 1) {
                    throw new AssertionError(
                            "Expected single-pass stream read, but opened " + openCounter.get() + " times");
                }
                return delegate.getInputStream();
            }

            @Override
            public void transferTo(File dest) throws IOException {
                delegate.transferTo(dest);
            }
        };
    }
}
