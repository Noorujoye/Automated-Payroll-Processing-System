package com.cubexO.payroll_system.controller.payroll;

import com.cubexO.payroll_system.entity.PayrollJob;
import com.cubexO.payroll_system.entity.UserAccount;
import com.cubexO.payroll_system.repository.PayrollJobRepository;
import com.cubexO.payroll_system.repository.PayrollNotificationRepository;
import com.cubexO.payroll_system.repository.PayrollRecordRepository;
import com.cubexO.payroll_system.repository.PayrollRowErrorRepository;
import com.cubexO.payroll_system.repository.UserAccountRepository;
import com.cubexO.payroll_system.service.PayrollCalculating;
import com.cubexO.payroll_system.service.auth.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "payroll.executor.core-pool-size=1",
        "payroll.executor.max-pool-size=1",
        "payroll.executor.queue-capacity=1",
        "payroll.executor.await-termination-seconds=5"
})
class AsyncTaskRejectionIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PayrollJobRepository jobRepository;

    @Autowired
    private PayrollRecordRepository recordRepository;

    @Autowired
    private PayrollRowErrorRepository errorRepository;

    @Autowired
    private PayrollNotificationRepository notificationRepository;

    @Autowired
    private UserAccountRepository userRepo;

    @Autowired
    private JwtService jwtService;

    @Value("${payroll.upload-dir}")
    private String uploadDir;

    @MockitoBean
    private PayrollCalculating payrollCalculating;

    private String adminToken;
    private CountDownLatch releaseWorker;

    @BeforeEach
    void setUp() throws IOException {
        notificationRepository.deleteAllInBatch();
        errorRepository.deleteAllInBatch();
        recordRepository.deleteAllInBatch();
        jobRepository.deleteAllInBatch();
        userRepo.deleteAllInBatch();
        clearUploads();

        UserAccount admin = userRepo.save(UserAccount.builder()
                .email("hr-admin@example.com")
                .fullName("HR Admin")
                .passwordHash("encoded-hash")
                .role(UserAccount.Role.HR_ADMIN)
                .build());
        adminToken = jwtService.generateToken(admin);
        releaseWorker = new CountDownLatch(1);
    }

    @AfterEach
    void tearDown() throws IOException {
        if (releaseWorker != null) {
            releaseWorker.countDown();
        }
        clearUploads();
    }

    @Test
    void returns503AndCleansStateWhenWorkerPoolAndQueueAreSaturated() throws Exception {
        CountDownLatch firstWorkerActive = new CountDownLatch(1);
        BigDecimal blockingMarker = new BigDecimal("10001");

        when(payrollCalculating.calculateNetSalary(any(), any(), any(), any())).thenAnswer(inv -> {
            BigDecimal salary = inv.getArgument(0);
            if (salary.compareTo(blockingMarker) == 0) {
                firstWorkerActive.countDown();
                assertTrue(releaseWorker.await(10, TimeUnit.SECONDS), "Worker latch timed out");
            }
            BigDecimal bonus = inv.getArgument(3);
            return salary.add(bonus);
        });

        // Pre-seed a FAILED job with a real CSV file to verify retry rejection rollback too
        Files.createDirectories(Path.of(uploadDir));
        UUID retryableJobId = UUID.randomUUID();
        Path retryCsv = Path.of(uploadDir).resolve(retryableJobId + "_2026-01.csv");
        Files.writeString(retryCsv, """
                employee_id,name,monthly_salary,working_days,present_days,bonus
                R1,Retry Emp,50000,20,20,0
                """, StandardCharsets.UTF_8);
        jobRepository.save(PayrollJob.builder()
                .jobId(retryableJobId)
                .payrollMonth("2026-01")
                .fileHash("retry-hash-" + retryableJobId)
                .filePath(retryCsv.toString())
                .jobStatus(PayrollJob.JobStatus.FAILED)
                .totalRows(1)
                .build());

        // 1. Job 1 occupies the single worker thread (1/1 busy)
        mockMvc.perform(multipart("/v1/payroll/upload")
                        .file(csvFile("job1.csv", "E1,One,10001,20,20,0"))
                        .param("payroll_month", "2026-02")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isAccepted());

        assertTrue(firstWorkerActive.await(5, TimeUnit.SECONDS), "Job 1 should start on worker thread");

        // 2. Job 2 fills the single queue slot (1/1 queued)
        mockMvc.perform(multipart("/v1/payroll/upload")
                        .file(csvFile("job2.csv", "E2,Two,50000,20,20,500"))
                        .param("payroll_month", "2026-03")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isAccepted());

        // 3. Job 3 overflows pool + queue -> AbortPolicy returns 503 without ghost job or orphan file
        mockMvc.perform(multipart("/v1/payroll/upload")
                        .file(csvFile("job3.csv", "E3,Three,60000,20,20,0"))
                        .param("payroll_month", "2026-04")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"))
                .andExpect(jsonPath("$.success").value(false));

        // Only retryableJob + Job 1 + Job 2 exist (Job 3 was rolled back cleanly)
        assertEquals(3, jobRepository.count());
        try (Stream<Path> files = Files.list(Path.of(uploadDir))) {
            assertEquals(3, files.count(), "Rejected Job 3 must not leave an orphan CSV file");
        }

        // 4. Retrying failed job while saturated returns 503 AND reverts status back to FAILED (not stuck QUEUED)
        mockMvc.perform(post("/v1/payroll/jobs/" + retryableJobId + "/retry")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"))
                .andExpect(jsonPath("$.success").value(false));

        PayrollJob revertedRetryJob = jobRepository.findById(retryableJobId).orElseThrow();
        assertEquals(PayrollJob.JobStatus.FAILED, revertedRetryJob.getJobStatus());
        assertTrue(revertedRetryJob.getErrorSummary().contains("queue is full"));

        // 5. Release Job 1 and verify both Job 1 and queued Job 2 complete normally
        releaseWorker.countDown();
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            long completed = jobRepository.findAll().stream()
                    .filter(j -> j.getJobStatus() == PayrollJob.JobStatus.COMPLETED)
                    .count();
            if (completed == 2) {
                break;
            }
            Thread.sleep(50);
        }
        long completedCount = jobRepository.findAll().stream()
                .filter(j -> j.getJobStatus() == PayrollJob.JobStatus.COMPLETED)
                .count();
        assertEquals(2, completedCount);
    }

    private MockMultipartFile csvFile(String filename, String row) {
        String content = "employee_id,name,monthly_salary,working_days,present_days,bonus\n" + row + "\n";
        return new MockMultipartFile("file", filename, "text/csv", content.getBytes(StandardCharsets.UTF_8));
    }

    private void clearUploads() throws IOException {
        Path path = Path.of(uploadDir);
        if (Files.exists(path)) {
            try (Stream<Path> files = Files.list(path)) {
                files.forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            }
        }
    }
}
