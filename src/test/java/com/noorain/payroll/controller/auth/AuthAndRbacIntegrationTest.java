package com.noorain.payroll.controller.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.noorain.payroll.entity.UserAccount;
import com.noorain.payroll.repository.UserAccountRepository;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthAndRbacIntegrationTest {

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private UserAccountRepository userRepo;

        @Autowired
        private PasswordEncoder passwordEncoder;

        @Autowired
        private ObjectMapper objectMapper;

        @BeforeEach
        void setUp() {
                userRepo.deleteAll();
        }

        @Test
        void publicRegisterAlwaysAssignsFinanceViewerEvenIfHrAdminRoleIsInjected() throws Exception {
                String maliciousPayload = """
                                {
                                  "email": "Attacker@Example.com",
                                  "fullName": "Sneaky User",
                                  "password": "StrongPassword123",
                                  "role": "HR_ADMIN"
                                }
                                """;

                MvcResult result = mockMvc.perform(post("/v1/auth/register")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(maliciousPayload))
                                .andExpect(status().isCreated())
                                .andExpect(jsonPath("$.success").value(true))
                                .andExpect(jsonPath("$.data.role").value("FINANCE_VIEWER"))
                                .andExpect(jsonPath("$.data.email").value("attacker@example.com"))
                                .andExpect(jsonPath("$.data.token").isNotEmpty())
                                .andReturn();

                UserAccount saved = userRepo.findByEmailIgnoreCase("attacker@example.com").orElseThrow();
                assertEquals(UserAccount.Role.FINANCE_VIEWER, saved.getRole());

                String viewerToken = extractToken(result);

                // Viewer can read payroll jobs (200), but is blocked (403) from HR_ADMIN
                // actions
                mockMvc.perform(get("/v1/payroll/jobs")
                                .header("Authorization", "Bearer " + viewerToken))
                                .andExpect(status().isOk());

                MockMultipartFile csv = new MockMultipartFile(
                                "file", "march.csv", "text/csv",
                                "employee_id,name,monthly_salary,working_days,present_days,bonus\nE1,Test,50000,22,22,0\n"
                                                .getBytes(StandardCharsets.UTF_8));

                mockMvc.perform(multipart("/v1/payroll/upload")
                                .file(csv)
                                .header("Authorization", "Bearer " + viewerToken))
                                .andExpect(status().isForbidden())
                                .andExpect(jsonPath("$.success").value(false));

                String createAdminPayload = """
                                {
                                  "email": "second-admin@example.com",
                                  "fullName": "Second Admin",
                                  "password": "StrongPassword123",
                                  "role": "HR_ADMIN"
                                }
                                """;

                mockMvc.perform(post("/v1/admin/users")
                                .header("Authorization", "Bearer " + viewerToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(createAdminPayload))
                                .andExpect(status().isForbidden())
                                .andExpect(jsonPath("$.success").value(false));
        }

        @Test
        void duplicateEmailRegistrationReturns409Conflict() throws Exception {
                String first = """
                                {
                                  "email": "viewer@example.com",
                                  "fullName": "Viewer One",
                                  "password": "StrongPassword123"
                                }
                                """;
                String duplicateDifferentCase = """
                                {
                                  "email": "VIEWER@Example.COM",
                                  "fullName": "Viewer Two",
                                  "password": "StrongPassword123"
                                }
                                """;

                mockMvc.perform(post("/v1/auth/register")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(first))
                                .andExpect(status().isCreated());

                mockMvc.perform(post("/v1/auth/register")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(duplicateDifferentCase))
                                .andExpect(status().isConflict())
                                .andExpect(jsonPath("$.success").value(false));

                // Invalid short password triggers @Valid -> 400 Bad Request
                mockMvc.perform(post("/v1/auth/register")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                                {
                                                  "email": "short@example.com",
                                                  "fullName": "Short Pass",
                                                  "password": "123"
                                                }
                                                """))
                                .andExpect(status().isBadRequest())
                                .andExpect(jsonPath("$.success").value(false));
        }

        @Test
        void loginWithWrongPasswordReturns401Unauthorized() throws Exception {
                seedUser("hr@example.com", "HR Admin", "CorrectPass123", UserAccount.Role.HR_ADMIN);

                String wrongLogin = """
                                {
                                  "email": "hr@example.com",
                                  "password": "WrongPassword123"
                                }
                                """;

                mockMvc.perform(post("/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(wrongLogin))
                                .andExpect(status().isUnauthorized())
                                .andExpect(jsonPath("$.success").value(false));
        }

        @Test
        void unauthenticatedAndTamperedTokenRequestsReturn401Unauthorized() throws Exception {
                mockMvc.perform(get("/v1/payroll/jobs"))
                                .andExpect(status().isUnauthorized())
                                .andExpect(jsonPath("$.success").value(false));

                mockMvc.perform(post("/v1/admin/users")
                                .header("Authorization", "Bearer invalid.jwt.token")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                                .andExpect(status().isUnauthorized())
                                .andExpect(jsonPath("$.success").value(false));
        }

        @Test
        void hrAdminCanCreateAnotherHrAdminWhoCanAccessAdminRoutes() throws Exception {
                seedUser("chief-hr@example.com", "Chief HR", "AdminPass123!", UserAccount.Role.HR_ADMIN);

                MvcResult loginResult = mockMvc.perform(post("/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                                {
                                                  "email": "chief-hr@example.com",
                                                  "password": "AdminPass123!"
                                                }
                                                """))
                                .andExpect(status().isOk())
                                .andReturn();

                String chiefToken = extractToken(loginResult);

                MvcResult createdResult = mockMvc.perform(post("/v1/admin/users")
                                .header("Authorization", "Bearer " + chiefToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                                {
                                                  "email": "delegate-hr@example.com",
                                                  "fullName": "Delegate HR",
                                                  "password": "DelegatePass123!",
                                                  "role": "HR_ADMIN"
                                                }
                                                """))
                                .andExpect(status().isCreated())
                                .andExpect(jsonPath("$.data.role").value("HR_ADMIN"))
                                .andReturn();

                String delegateToken = extractToken(createdResult);
                assertEquals(UserAccount.Role.HR_ADMIN,
                                userRepo.findByEmailIgnoreCase("delegate-hr@example.com").orElseThrow().getRole());

                // New HR_ADMIN passes authorization on upload (hits 400 validation for empty
                // file, not 401/403)
                MockMultipartFile emptyCsv = new MockMultipartFile(
                                "file", "empty.csv", "text/csv", new byte[0]);
                mockMvc.perform(multipart("/v1/payroll/upload")
                                .file(emptyCsv)
                                .header("Authorization", "Bearer " + delegateToken))
                                .andExpect(status().isBadRequest());
        }

        private void seedUser(String email, String fullName, String rawPassword, UserAccount.Role role) {
                userRepo.save(UserAccount.builder()
                                .email(email)
                                .fullName(fullName)
                                .passwordHash(passwordEncoder.encode(rawPassword))
                                .role(role)
                                .build());
        }

        private String extractToken(MvcResult result) throws Exception {
                JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
                return root.path("data").path("token").asString();
        }
}
