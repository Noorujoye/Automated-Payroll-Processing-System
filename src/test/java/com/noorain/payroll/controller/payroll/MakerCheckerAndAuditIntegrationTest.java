package com.noorain.payroll.controller.payroll;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MakerCheckerAndAuditIntegrationTest {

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

        @Value("${payroll.upload-dir}")
        private String uploadDir;

        private String adminMakerToken;
        private String adminCheckerToken;
        private String viewerToken;

        @BeforeEach
        void setUp() throws IOException {
                notificationRepository.deleteAllInBatch();
                errorRepository.deleteAllInBatch();
                recordRepository.deleteAllInBatch();
                jobRepository.deleteAllInBatch();
                userRepo.deleteAllInBatch();
                clearUploads();

                UserAccount maker = userRepo.save(UserAccount.builder()
                                .email("maker-hr@example.com")
                                .fullName("Maker Admin")
                                .passwordHash("hash")
                                .role(UserAccount.Role.HR_ADMIN)
                                .build());
                UserAccount checker = userRepo.save(UserAccount.builder()
                                .email("checker-hr@example.com")
                                .fullName("Checker Admin")
                                .passwordHash("hash")
                                .role(UserAccount.Role.HR_ADMIN)
                                .build());
                UserAccount viewer = userRepo.save(UserAccount.builder()
                                .email("viewer@example.com")
                                .fullName("Finance Viewer")
                                .passwordHash("hash")
                                .role(UserAccount.Role.FINANCE_VIEWER)
                                .build());

                adminMakerToken = jwtService.generateToken(maker);
                adminCheckerToken = jwtService.generateToken(checker);
                viewerToken = jwtService.generateToken(viewer);
        }

        @AfterEach
        void tearDown() throws IOException {
                clearUploads();
        }

        @Test
        void enforcesMakerCheckerAndRecordsFullAuditTrailOnApproveAndVoid() throws Exception {
                MockMultipartFile csv = new MockMultipartFile(
                                "file",
                                "audit-march.csv",
                                "text/csv",
                                """
                                                employee_id,name,monthly_salary,working_days,present_days,bonus
                                                E101,Valid Emp,60000,20,20,5000
                                                E102,Bad Salary,-10,20,20,0
                                                """.getBytes(StandardCharsets.UTF_8));

                MvcResult uploadResult = mockMvc.perform(multipart("/v1/payroll/upload")
                                .file(csv)
                                .param("payroll_month", "2026-03")
                                .header("Authorization", "Bearer " + adminMakerToken))
                                .andExpect(status().isAccepted())
                                .andExpect(jsonPath("$.data.createdBy").value("maker-hr@example.com"))
                                .andReturn();

                JsonNode uploadJson = objectMapper.readTree(uploadResult.getResponse().getContentAsString());
                UUID jobId = UUID.fromString(uploadJson.path("data").path("jobId").asString());
                awaitJobTerminal(jobId);

                // Maker (uploader) CANNOT approve their own upload -> 403 Forbidden
                mockMvc.perform(post("/v1/payroll/jobs/" + jobId + "/approve")
                                .header("Authorization", "Bearer " + adminMakerToken))
                                .andExpect(status().isForbidden())
                                .andExpect(jsonPath("$.success").value(false))
                                .andExpect(jsonPath("$.message").value(
                                                "Maker-checker policy: uploader cannot approve their own payroll job."));

                // Finance viewer also cannot approve -> 403 Forbidden
                mockMvc.perform(post("/v1/payroll/jobs/" + jobId + "/approve")
                                .header("Authorization", "Bearer " + viewerToken))
                                .andExpect(status().isForbidden());

                // A second HR_ADMIN (checker) CAN approve -> 200 OK + audit fields recorded
                mockMvc.perform(post("/v1/payroll/jobs/" + jobId + "/approve")
                                .header("Authorization", "Bearer " + adminCheckerToken))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.approvalStatus").value("APPROVED"))
                                .andExpect(jsonPath("$.data.createdBy").value("maker-hr@example.com"))
                                .andExpect(jsonPath("$.data.approvedBy").value("checker-hr@example.com"))
                                .andExpect(jsonPath("$.data.approvedAt").isNotEmpty());

                // Results endpoint and error CSV include structured errorCode
                mockMvc.perform(get("/v1/payroll/jobs/" + jobId + "/results")
                                .header("Authorization", "Bearer " + viewerToken))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.errors[0].errorCode").value("NEGATIVE_AMOUNT"));

                MvcResult asyncErrorCsv = mockMvc.perform(get("/v1/payroll/jobs/" + jobId + "/errors/download")
                                .header("Authorization", "Bearer " + viewerToken))
                                .andExpect(request().asyncStarted())
                                .andReturn();
                MvcResult errorCsvResult = mockMvc.perform(asyncDispatch(asyncErrorCsv))
                                .andExpect(status().isOk())
                                .andReturn();
                String errorCsv = errorCsvResult.getResponse().getContentAsString();
                assertTrue(errorCsv.contains("row_number,employee_id,error_code,error_message,raw_row_data"));
                assertTrue(errorCsv.contains("NEGATIVE_AMOUNT"));

                // Second job voided by checker records voidedBy + voidedAt
                MockMultipartFile secondCsv = new MockMultipartFile(
                                "file",
                                "audit-april.csv",
                                "text/csv",
                                """
                                                employee_id,name,monthly_salary,working_days,present_days,bonus
                                                E201,Voidable Emp,50000,20,20,0
                                                """.getBytes(StandardCharsets.UTF_8));
                MvcResult secondUpload = mockMvc.perform(multipart("/v1/payroll/upload")
                                .file(secondCsv)
                                .param("payroll_month", "2026-04")
                                .header("Authorization", "Bearer " + adminMakerToken))
                                .andExpect(status().isAccepted())
                                .andReturn();
                UUID secondJobId = UUID.fromString(
                                objectMapper.readTree(secondUpload.getResponse().getContentAsString())
                                                .path("data").path("jobId").asString());
                awaitJobTerminal(secondJobId);

                mockMvc.perform(post("/v1/payroll/jobs/" + secondJobId + "/void")
                                .header("Authorization", "Bearer " + adminCheckerToken))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.approvalStatus").value("VOIDED"))
                                .andExpect(jsonPath("$.data.createdBy").value("maker-hr@example.com"))
                                .andExpect(jsonPath("$.data.voidedBy").value("checker-hr@example.com"))
                                .andExpect(jsonPath("$.data.voidedAt").isNotEmpty());
        }

        @Test
        void missingNotificationReturns404AndPaginatedJobsUseStableDtoStructure() throws Exception {
                mockMvc.perform(post("/v1/notifications/" + UUID.randomUUID() + "/read")
                                .header("Authorization", "Bearer " + viewerToken))
                                .andExpect(status().isNotFound())
                                .andExpect(jsonPath("$.success").value(false));

                // Stable Spring Data PagedModel VIA_DTO shape exposes content and page metadata
                mockMvc.perform(get("/v1/payroll/jobs")
                                .header("Authorization", "Bearer " + viewerToken))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.content").isArray())
                                .andExpect(jsonPath("$.data.page.size").exists());
        }

        private void awaitJobTerminal(UUID jobId) throws InterruptedException {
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
                fail("Timed out waiting for job " + jobId + " to reach terminal status");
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
