package com.noorain.payroll.integration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.noorain.payroll.entity.PayrollJob;
import com.noorain.payroll.entity.UserAccount;
import com.noorain.payroll.repository.PayrollJobRepository;
import com.noorain.payroll.repository.PayrollRecordRepository;
import com.noorain.payroll.repository.UserAccountRepository;
import com.noorain.payroll.service.auth.JwtService;

import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end integration test against real PostgreSQL 16 and Redis 7
 * containers.
 * Automatically skipped via {@code disabledWithoutDocker = true} when no Docker
 * daemon is running.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
                "payroll.bootstrap-admin.enabled=false",
                "payroll.recover-on-startup=false",
                "payroll.upload-dir=target/tc-uploads",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "management.health.redis.enabled=true"
})
class PostgresAndRedisTestcontainersTest {

        @Container
        @ServiceConnection
        static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

        @Container
        @ServiceConnection(name = "redis")
        static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private PayrollJobRepository jobRepository;

        @Autowired
        private PayrollRecordRepository recordRepository;

        @Autowired
        private UserAccountRepository userRepo;

        @Autowired
        private StringRedisTemplate redisTemplate;

        @Autowired
        private JwtService jwtService;

        @Autowired
        private ObjectMapper objectMapper;

        private String adminToken;

        @BeforeEach
        void setUp() {
                recordRepository.deleteAllInBatch();
                jobRepository.deleteAllInBatch();
                userRepo.deleteAllInBatch();
                adminToken = jwtService.generateToken(userRepo.save(UserAccount.builder()
                                .email("tc-admin@example.com")
                                .fullName("TC Admin")
                                .passwordHash("hash")
                                .role(UserAccount.Role.HR_ADMIN)
                                .build()));
        }

        @Test
        void processesBatchAgainstRealPostgresCachesSummaryInRedisAndEvictsOnVoid() throws Exception {
                StringBuilder csv = new StringBuilder(
                                "employee_id,name,monthly_salary,working_days,present_days,bonus\n");
                for (int i = 1; i <= 260; i++) {
                        csv.append("TC").append(i).append(",Employee ").append(i).append(",50000,20,20,1000\n");
                }
                MockMultipartFile file = new MockMultipartFile(
                                "file", "tc.csv", "text/csv", csv.toString().getBytes(StandardCharsets.UTF_8));

                MvcResult uploadResult = mockMvc.perform(multipart("/v1/payroll/upload")
                                .file(file)
                                .param("payroll_month", "2026-12")
                                .header("Authorization", "Bearer " + adminToken))
                                .andExpect(status().isAccepted())
                                .andReturn();

                UUID jobId = UUID.fromString(objectMapper.readTree(uploadResult.getResponse().getContentAsString())
                                .path("data").path("jobId").asString());

                long deadline = System.currentTimeMillis() + 10_000;
                PayrollJob finished;
                do {
                        finished = jobRepository.findById(jobId).orElseThrow();
                        if (finished.getJobStatus() == PayrollJob.JobStatus.COMPLETED) {
                                break;
                        }
                        Thread.sleep(50);
                } while (System.currentTimeMillis() < deadline);

                assertEquals(PayrollJob.JobStatus.COMPLETED, finished.getJobStatus());
                assertEquals(260, recordRepository.findByJobIdOrderByIdAsc(jobId, PageRequest.of(0, 300))
                                .getTotalElements());

                // Real Redis summary caching + Actuator health check
                mockMvc.perform(get("/v1/payroll/jobs/" + jobId + "/summary")
                                .header("Authorization", "Bearer " + adminToken))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.processedEmployees").value(260));

                assertNotNull(redisTemplate.opsForValue().get("payroll:summary:" + jobId));

                mockMvc.perform(get("/actuator/health")
                                .header("Authorization", "Bearer " + adminToken))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.components.db.status").value("UP"))
                                .andExpect(jsonPath("$.components.redis.status").value("UP"));

                // Voiding evicts Redis cache and bulk-deletes all 260 PostgreSQL rows
                mockMvc.perform(post("/v1/payroll/jobs/" + jobId + "/void")
                                .header("Authorization", "Bearer " + adminToken))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.approvalStatus").value("VOIDED"));

                assertNull(redisTemplate.opsForValue().get("payroll:summary:" + jobId));
                assertEquals(0, recordRepository.findByJobIdOrderByIdAsc(jobId, PageRequest.of(0, 10))
                                .getTotalElements());
        }
}
