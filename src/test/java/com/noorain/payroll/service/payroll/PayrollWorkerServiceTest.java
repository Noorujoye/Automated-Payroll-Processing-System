package com.noorain.payroll.service.payroll;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

import com.noorain.payroll.entity.PayrollJob;
import com.noorain.payroll.entity.PayrollRecord;
import com.noorain.payroll.entity.PayrollRowError;
import com.noorain.payroll.event.PayrollJobCompletedEvent;
import com.noorain.payroll.event.PayrollProgressEvent;
import com.noorain.payroll.repository.PayrollJobRepository;
import com.noorain.payroll.repository.PayrollNotificationRepository;
import com.noorain.payroll.repository.PayrollRecordRepository;
import com.noorain.payroll.repository.PayrollRowErrorRepository;
import com.noorain.payroll.service.payroll.PayrollWorkerService;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@RecordApplicationEvents
class PayrollWorkerServiceTest {

        @Autowired
        private PayrollWorkerService workerService;

        @Autowired
        private PayrollJobRepository jobRepository;

        @Autowired
        private PayrollRecordRepository recordRepository;

        @Autowired
        private PayrollRowErrorRepository errorRepository;

        @Autowired
        private PayrollNotificationRepository notificationRepository;

        @Autowired
        private ApplicationEvents applicationEvents;

        @TempDir
        Path tempDir;

        @BeforeEach
        void cleanDb() {
                notificationRepository.deleteAllInBatch();
                errorRepository.deleteAllInBatch();
                recordRepository.deleteAllInBatch();
                jobRepository.deleteAllInBatch();
        }

        @Test
        void processesMultiBatchValidCsvAndPublishesProgressAndCompletionEvents() throws IOException {
                StringBuilder csv = new StringBuilder(
                                "employee_id,name,monthly_salary,working_days,present_days,bonus\n");
                for (int i = 1; i <= 260; i++) {
                        csv.append("E").append(i)
                                        .append(",Employee ").append(i)
                                        .append(",60000,20,15,2000\n");
                }
                Path csvPath = writeCsv("batch260.csv", csv.toString());
                PayrollJob job = createQueuedJob("2026-03", csvPath);

                workerService.processPayrollFileInternal(job.getJobId(), csvPath, YearMonth.of(2026, 3));

                PayrollJob finished = jobRepository.findById(job.getJobId()).orElseThrow();
                assertEquals(PayrollJob.JobStatus.COMPLETED, finished.getJobStatus());
                assertEquals(260, finished.getTotalRows());
                assertEquals(260, finished.getProcessedRows());
                assertEquals(260, finished.getSuccessCount());
                assertEquals(0, finished.getFailedCount());
                assertNotNull(finished.getStartedAt());
                assertNotNull(finished.getCompletedAt());
                assertEquals(Files.size(csvPath), finished.getTotalBytes());
                assertEquals(finished.getTotalBytes(), finished.getProcessedBytes());

                var records = recordRepository.findByJobIdOrderByIdAsc(job.getJobId(), PageRequest.of(0, 300));
                assertEquals(260, records.getTotalElements());
                // 60000 * 15 / 20 + 2000 = 47000.00
                assertEquals(new BigDecimal("47000.00"), records.getContent().getFirst().getNetSalary());

                long progressEvents = applicationEvents.stream(PayrollProgressEvent.class)
                                .filter(e -> e.jobId().equals(job.getJobId()))
                                .count();
                assertTrue(progressEvents >= 3, "Expected initial, mid-batch (250), and final progress events");

                List<PayrollJobCompletedEvent> completedEvents = applicationEvents
                                .stream(PayrollJobCompletedEvent.class)
                                .filter(e -> e.jobId().equals(job.getJobId()))
                                .toList();
                assertEquals(1, completedEvents.size());
                assertEquals(PayrollJob.JobStatus.COMPLETED, completedEvents.getFirst().status());
                assertEquals(260, completedEvents.getFirst().successCount());
        }

        @Test
        void isolatesInvalidAndDuplicateRowsAsPartialWithoutFailingValidRows() throws IOException {
                String csv = """
                                employee_id,name,monthly_salary,working_days,present_days,bonus
                                E101,"Rahul, Kumar",60000,22,22,5000

                                E102,Bad Salary,-100,22,20,0
                                E103,Over Present,50000,20,25,0
                                ,Missing Id,50000,20,20,0
                                E104,Bad Decimal,50.123,20,20,0
                                E101,Duplicate In File,60000,22,22,5000
                                E105,Valid Second,44000,22,11,1000
                                """;
                Path csvPath = writeCsv("partial.csv", csv);
                PayrollJob job = createQueuedJob("2026-04", csvPath);

                workerService.processPayrollFileInternal(job.getJobId(), csvPath, YearMonth.of(2026, 4));

                PayrollJob finished = jobRepository.findById(job.getJobId()).orElseThrow();
                assertEquals(PayrollJob.JobStatus.PARTIAL, finished.getJobStatus());
                assertEquals(7, finished.getTotalRows()); // blank row is skipped
                assertEquals(2, finished.getSuccessCount());
                assertEquals(5, finished.getFailedCount());

                var records = recordRepository.findByJobIdOrderByIdAsc(job.getJobId(), PageRequest.of(0, 10))
                                .getContent();
                assertEquals(2, records.size());
                assertEquals("E101", records.get(0).getEmployeeId());
                assertEquals(new BigDecimal("65000.00"), records.get(0).getNetSalary());
                assertEquals("E105", records.get(1).getEmployeeId());
                assertEquals(new BigDecimal("23000.00"), records.get(1).getNetSalary());

                List<PayrollRowError> errors = errorRepository.findByJobIdOrderByRowNumberAsc(
                                job.getJobId(), PageRequest.of(0, 10)).getContent();
                assertEquals(5, errors.size());
                assertTrue(errors.stream().anyMatch(e -> "NEGATIVE_AMOUNT".equals(e.getErrorCode())
                                && e.getErrorMessage().contains("monthly_salary cannot be negative")));
                assertTrue(errors.stream().anyMatch(e -> "INVALID_ATTENDANCE_DAYS".equals(e.getErrorCode())
                                && e.getErrorMessage().contains("present_days cannot exceed working_days")));
                assertTrue(errors.stream().anyMatch(e -> "MISSING_REQUIRED_FIELD".equals(e.getErrorCode())
                                && e.getErrorMessage().contains("employee_id is required")));
                assertTrue(errors.stream().anyMatch(e -> "INVALID_NUMBER_FORMAT".equals(e.getErrorCode())
                                && e.getErrorMessage().contains("max 2 decimals")));
                assertTrue(errors.stream().anyMatch(e -> "DUPLICATE_IN_FILE".equals(e.getErrorCode())
                                && e.getErrorMessage().contains("Duplicate employee E101")));
        }

        @Test
        void rejectsCrossJobDuplicateEmployeeForSameMonth() throws IOException {
                Path firstCsv = writeCsv("first.csv", """
                                employee_id,name,monthly_salary,working_days,present_days,bonus
                                E200,Already Paid,50000,20,20,0
                                """);
                PayrollJob firstJob = createQueuedJob("2026-05", firstCsv);
                workerService.processPayrollFileInternal(firstJob.getJobId(), firstCsv, YearMonth.of(2026, 5));

                Path secondCsv = writeCsv("second.csv", """
                                employee_id,name,monthly_salary,working_days,present_days,bonus
                                E200,Already Paid,50000,20,20,0
                                E201,New Employee,40000,20,20,1000
                                """);
                PayrollJob secondJob = createQueuedJob("2026-05", secondCsv);
                workerService.processPayrollFileInternal(secondJob.getJobId(), secondCsv, YearMonth.of(2026, 5));

                PayrollJob finishedSecond = jobRepository.findById(secondJob.getJobId()).orElseThrow();
                assertEquals(PayrollJob.JobStatus.PARTIAL, finishedSecond.getJobStatus());
                assertEquals(1, finishedSecond.getSuccessCount());
                assertEquals(1, finishedSecond.getFailedCount());

                var errors = errorRepository.findByJobIdOrderByRowNumberAsc(
                                secondJob.getJobId(), PageRequest.of(0, 10)).getContent();
                assertEquals(1, errors.size());
                assertTrue(errors.getFirst().getErrorMessage()
                                .contains("Duplicate payroll record for employee E200 in 2026-05"));
        }

        @Test
        void retryAfterMidJobCrashSkipsAlreadySavedBatchIdempotently() throws IOException {
                StringBuilder csv = new StringBuilder(
                                "employee_id,name,monthly_salary,working_days,present_days,bonus\n");
                for (int i = 1; i <= 260; i++) {
                        csv.append("R").append(i).append(",Emp ").append(i).append(",30000,20,20,0\n");
                }
                Path csvPath = writeCsv("crash-retry.csv", csv.toString());
                PayrollJob job = createQueuedJob("2026-06", csvPath);

                // Simulate Batch 1 (rows 1..250) having already committed before a crash
                List<PayrollRecord> preCommittedBatch = new java.util.ArrayList<>(250);
                for (int i = 1; i <= 250; i++) {
                        preCommittedBatch.add(PayrollRecord.builder()
                                        .jobId(job.getJobId())
                                        .sourceRowNumber(i)
                                        .employeeId("R" + i)
                                        .employeeName("Emp " + i)
                                        .payrollMonth("2026-06")
                                        .monthlySalary(new BigDecimal("30000.00"))
                                        .workingDays(new BigDecimal("20.00"))
                                        .presentDays(new BigDecimal("20.00"))
                                        .bonus(BigDecimal.ZERO.setScale(2))
                                        .netSalary(new BigDecimal("30000.00"))
                                        .build());
                }
                recordRepository.saveAll(preCommittedBatch);

                workerService.processPayrollFileInternal(job.getJobId(), csvPath, YearMonth.of(2026, 6));

                PayrollJob finished = jobRepository.findById(job.getJobId()).orElseThrow();
                assertEquals(PayrollJob.JobStatus.COMPLETED, finished.getJobStatus());
                assertEquals(260, finished.getTotalRows());
                assertEquals(260, finished.getSuccessCount());
                assertEquals(0, finished.getFailedCount());
                assertEquals(260, recordRepository.findByJobIdOrderByIdAsc(job.getJobId(), PageRequest.of(0, 300))
                                .getTotalElements());
        }

        @Test
        void marksEmptyAndAllInvalidCsvAsFailed() throws IOException {
                Path emptyCsv = writeCsv("empty.csv",
                                "employee_id,name,monthly_salary,working_days,present_days,bonus\n");
                PayrollJob emptyJob = createQueuedJob("2026-07", emptyCsv);
                workerService.processPayrollFileInternal(emptyJob.getJobId(), emptyCsv, YearMonth.of(2026, 7));

                PayrollJob finishedEmpty = jobRepository.findById(emptyJob.getJobId()).orElseThrow();
                assertEquals(PayrollJob.JobStatus.FAILED, finishedEmpty.getJobStatus());
                assertEquals("CSV file contains no employee records.", finishedEmpty.getErrorSummary());

                Path allBadCsv = writeCsv("all-bad.csv", """
                                employee_id,name,monthly_salary,working_days,present_days,bonus
                                E1,Bad1,-1,20,20,0
                                E2,Bad2,1000,0,0,0
                                """);
                PayrollJob allBadJob = createQueuedJob("2026-08", allBadCsv);
                workerService.processPayrollFileInternal(allBadJob.getJobId(), allBadCsv, YearMonth.of(2026, 8));

                PayrollJob finishedBad = jobRepository.findById(allBadJob.getJobId()).orElseThrow();
                assertEquals(PayrollJob.JobStatus.FAILED, finishedBad.getJobStatus());
                assertEquals(0, finishedBad.getSuccessCount());
                assertEquals(2, finishedBad.getFailedCount());
                assertTrue(finishedBad.getErrorSummary().contains("All 2 rows failed validation"));
        }

        @Test
        void handlesMissingFileFatalErrorGracefullyAndPublishesCompletedEvent() {
                Path missingPath = tempDir.resolve("does-not-exist.csv");
                PayrollJob job = createQueuedJob("2026-09", missingPath);

                workerService.processPayrollFileInternal(job.getJobId(), missingPath, YearMonth.of(2026, 9));

                PayrollJob failed = jobRepository.findById(job.getJobId()).orElseThrow();
                assertEquals(PayrollJob.JobStatus.FAILED, failed.getJobStatus());
                assertNotNull(failed.getCompletedAt());
                assertTrue(failed.getErrorSummary().startsWith("Fatal file error:"));

                List<PayrollJobCompletedEvent> events = applicationEvents.stream(PayrollJobCompletedEvent.class)
                                .filter(e -> e.jobId().equals(job.getJobId()))
                                .toList();
                assertEquals(1, events.size());
                assertEquals(PayrollJob.JobStatus.FAILED, events.getFirst().status());
        }

        @Test
        void asyncProxyProcessesJobOffCallingThread() throws Exception {
                Path csvPath = writeCsv("async.csv", """
                                employee_id,name,monthly_salary,working_days,present_days,bonus
                                A1,Async Emp,50000,25,25,500
                                """);
                PayrollJob job = createQueuedJob("2026-10", csvPath);

                workerService.processPayrollFile(job.getJobId(), csvPath, YearMonth.of(2026, 10));

                long deadline = System.currentTimeMillis() + 5000;
                PayrollJob current;
                do {
                        current = jobRepository.findById(job.getJobId()).orElseThrow();
                        if (current.getJobStatus() == PayrollJob.JobStatus.COMPLETED) {
                                break;
                        }
                        Thread.sleep(50);
                } while (System.currentTimeMillis() < deadline);

                assertEquals(PayrollJob.JobStatus.COMPLETED, current.getJobStatus());
                assertEquals(1, current.getSuccessCount());
        }

        @Test
        void stopsExecutionCleanlyWhenCancelledBeforeProcessing() throws Exception {
                Path csvPath = writeCsv("cancelled.csv", """
                                employee_id,name,monthly_salary,working_days,present_days,bonus
                                C1,Cancelled Emp,50000,25,25,500
                                """);
                PayrollJob job = createQueuedJob("2026-12", csvPath);

                workerService.requestCancellation(job.getJobId());
                workerService.processPayrollFileInternal(job.getJobId(), csvPath, YearMonth.of(2026, 12));

                assertEquals(0, recordRepository.findByJobIdOrderByIdAsc(job.getJobId(), PageRequest.of(0, 10))
                                .getTotalElements());
        }

        private Path writeCsv(String fileName, String content) throws IOException {
                Path path = tempDir.resolve(fileName);
                Files.writeString(path, content, StandardCharsets.UTF_8);
                return path;
        }

        private PayrollJob createQueuedJob(String month, Path filePath) {
                UUID jobId = UUID.randomUUID();
                return jobRepository.save(PayrollJob.builder()
                                .jobId(jobId)
                                .payrollMonth(month)
                                .fileHash("hash-" + jobId)
                                .filePath(filePath.toString())
                                .jobStatus(PayrollJob.JobStatus.QUEUED)
                                .totalRows(0)
                                .build());
        }
}
