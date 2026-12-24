package com.noorain.payroll.actuator;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.noorain.payroll.entity.PayrollJob;
import com.noorain.payroll.entity.UserAccount;
import com.noorain.payroll.repository.PayrollJobRepository;
import com.noorain.payroll.repository.PayrollNotificationRepository;
import com.noorain.payroll.repository.PayrollRecordRepository;
import com.noorain.payroll.repository.PayrollRowErrorRepository;
import com.noorain.payroll.repository.UserAccountRepository;
import com.noorain.payroll.service.auth.JwtService;

import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics
@ActiveProfiles("test")
class ActuatorAndMetricsIntegrationTest {

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private UserAccountRepository userRepo;

        @Autowired
        private PayrollJobRepository jobRepository;

        @Autowired
        private PayrollRecordRepository recordRepository;

        @Autowired
        private PayrollRowErrorRepository errorRepository;

        @Autowired
        private PayrollNotificationRepository notificationRepository;

        @Autowired
        private JwtService jwtService;

        @Autowired
        private ObjectMapper objectMapper;

        @Autowired
        private MeterRegistry meterRegistry;

        @Value("${payroll.upload-dir}")
        private String uploadDir;

        private String makerToken;
        private String checkerToken;
        private String viewerToken;

        @BeforeEach
        void setUp() throws IOException {
                notificationRepository.deleteAllInBatch();
                errorRepository.deleteAllInBatch();
                recordRepository.deleteAllInBatch();
                jobRepository.deleteAllInBatch();
                userRepo.deleteAllInBatch();
                clearUploads();

                makerToken = jwtService.generateToken(userRepo.save(UserAccount.builder()
                                .email("metrics-maker@example.com")
                                .fullName("Metrics Maker")
                                .passwordHash("hash")
                                .role(UserAccount.Role.HR_ADMIN)
                                .build()));
                checkerToken = jwtService.generateToken(userRepo.save(UserAccount.builder()
                                .email("metrics-checker@example.com")
                                .fullName("Metrics Checker")
                                .passwordHash("hash")
                                .role(UserAccount.Role.HR_ADMIN)
                                .build()));
                viewerToken = jwtService.generateToken(userRepo.save(UserAccount.builder()
                                .email("metrics-viewer@example.com")
                                .fullName("Metrics Viewer")
                                .passwordHash("hash")
                                .role(UserAccount.Role.FINANCE_VIEWER)
                                .build()));
        }

        @AfterEach
        void tearDown() throws IOException {
                clearUploads();
        }

        @Test
        void healthProbesArePublicWhileMetricsAndPrometheusRequireHrAdmin() throws Exception {
                // Liveness & readiness probes are open for Docker/K8s, hiding sensitive details
                mockMvc.perform(get("/actuator/health"))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.status").value("UP"))
                                .andExpect(jsonPath("$.components").doesNotExist());

                mockMvc.perform(get("/actuator/health/liveness"))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.status").value("UP"));

                mockMvc.perform(get("/actuator/health/readiness"))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.status").value("UP"));

                // Prometheus & metrics endpoints reject unauthenticated (401) and
                // FINANCE_VIEWER (403)
                mockMvc.perform(get("/actuator/prometheus"))
                                .andExpect(status().isUnauthorized());

                mockMvc.perform(get("/actuator/metrics"))
                                .andExpect(status().isUnauthorized());

                mockMvc.perform(get("/actuator/prometheus")
                                .header("Authorization", "Bearer " + viewerToken))
                                .andExpect(status().isForbidden());

                // Authorized HR_ADMIN sees detailed health components including custom
                // payrollStorage check
                mockMvc.perform(get("/actuator/health")
                                .header("Authorization", "Bearer " + makerToken))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.status").value("UP"))
                                .andExpect(jsonPath("$.components.db.status").value("UP"))
                                .andExpect(jsonPath("$.components.payrollStorage.status").value("UP"));
        }

        @Test
        void recordsPayrollBusinessMetricsAndExposesPrometheusScrapeOutput() throws Exception {
                double successBefore = counterValue("payroll.rows.processed", "outcome", "success");
                double failedBefore = counterValue("payroll.rows.processed", "outcome", "failed");
                double acceptedBefore = counterValue("payroll.jobs.uploaded", "outcome", "accepted");
                double approvedBefore = counterValue("payroll.jobs.approved");

                MockMultipartFile csv = new MockMultipartFile(
                                "file",
                                "metrics.csv",
                                "text/csv",
                                """
                                                employee_id,name,monthly_salary,working_days,present_days,bonus
                                                M1,Valid One,50000,20,20,1000
                                                M2,Valid Two,60000,20,20,2000
                                                M3,Invalid Row,-500,20,20,0
                                                """.getBytes(StandardCharsets.UTF_8));

                MvcResult uploadResult = mockMvc.perform(multipart("/v1/payroll/upload")
                                .file(csv)
                                .param("payroll_month", "2026-11")
                                .header("Authorization", "Bearer " + makerToken))
                                .andExpect(status().isAccepted())
                                .andReturn();

                UUID jobId = UUID.fromString(objectMapper.readTree(uploadResult.getResponse().getContentAsString())
                                .path("data").path("jobId").asString());
                awaitTerminal(jobId);

                mockMvc.perform(post("/v1/payroll/jobs/" + jobId + "/approve")
                                .header("Authorization", "Bearer " + checkerToken))
                                .andExpect(status().isOk());

                assertTrue(counterValue("payroll.jobs.uploaded", "outcome", "accepted") >= acceptedBefore + 1.0);
                assertTrue(counterValue("payroll.rows.processed", "outcome", "success") >= successBefore + 2.0);
                assertTrue(counterValue("payroll.rows.processed", "outcome", "failed") >= failedBefore + 1.0);
                assertTrue(counterValue("payroll.jobs.approved") >= approvedBefore + 1.0);

                mockMvc.perform(get("/actuator/metrics/payroll.executor.queue.size")
                                .header("Authorization", "Bearer " + makerToken))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.name").value("payroll.executor.queue.size"));

                MvcResult promResult = mockMvc.perform(get("/actuator/prometheus")
                                .header("Authorization", "Bearer " + makerToken))
                                .andExpect(status().isOk())
                                .andReturn();

                String promBody = promResult.getResponse().getContentAsString();
                assertTrue(promBody.contains("payroll_rows_processed_total"));
                assertTrue(promBody.contains("payroll_job_duration_seconds"));
                assertTrue(promBody.contains("payroll_executor_active_threads"));
        }

        private double counterValue(String name, String... tags) {
                var counter = meterRegistry.find(name).tags(tags).counter();
                return counter != null ? counter.count() : 0.0;
        }

        private void awaitTerminal(UUID jobId) throws InterruptedException {
                long deadline = System.currentTimeMillis() + 5000;
                while (System.currentTimeMillis() < deadline) {
                        PayrollJob job = jobRepository.findById(jobId).orElseThrow();
                        if (job.getJobStatus() == PayrollJob.JobStatus.COMPLETED
                                        || job.getJobStatus() == PayrollJob.JobStatus.PARTIAL
                                        || job.getJobStatus() == PayrollJob.JobStatus.FAILED) {
                                return;
                        }
                        Thread.sleep(50);
                }
                throw new AssertionError("Timed out waiting for job " + jobId);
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
