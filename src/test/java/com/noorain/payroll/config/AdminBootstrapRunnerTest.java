package com.noorain.payroll.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import com.noorain.payroll.config.AdminBootstrapRunner;
import com.noorain.payroll.entity.UserAccount;
import com.noorain.payroll.repository.UserAccountRepository;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "payroll.bootstrap-admin.enabled=true",
        "payroll.bootstrap-admin.email=bootstrap@payroll.local",
        "payroll.bootstrap-admin.full-name=Bootstrap Admin",
        "payroll.bootstrap-admin.password=BootstrapPass123!"
})
class AdminBootstrapRunnerTest {

    @Autowired
    private AdminBootstrapRunner bootstrapRunner;

    @Autowired
    private UserAccountRepository userRepo;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void verifySeededOnceOnStartup() {
        assertTrue(userRepo.existsByRole(UserAccount.Role.HR_ADMIN));
    }

    @Test
    void bootstrapIsIdempotentAcrossRepeatedRuns() {
        long countBefore = userRepo.count();
        UserAccount seeded = userRepo.findByEmailIgnoreCase("bootstrap@payroll.local").orElseThrow();

        assertEquals(UserAccount.Role.HR_ADMIN, seeded.getRole());
        assertTrue(passwordEncoder.matches("BootstrapPass123!", seeded.getPasswordHash()));

        // Re-running must not create duplicates or fail
        bootstrapRunner.run(new DefaultApplicationArguments());
        assertEquals(countBefore, userRepo.count());
    }
}
