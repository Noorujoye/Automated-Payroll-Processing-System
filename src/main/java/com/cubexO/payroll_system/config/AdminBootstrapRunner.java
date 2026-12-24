package com.cubexO.payroll_system.config;

import com.cubexO.payroll_system.entity.UserAccount;
import com.cubexO.payroll_system.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

@Component
@Slf4j
@RequiredArgsConstructor
public class AdminBootstrapRunner implements ApplicationRunner {

    private final UserAccountRepository userRepo;
    private final PasswordEncoder passwordEncoder;

    @Value("${payroll.bootstrap-admin.enabled:false}")
    private boolean enabled;

    @Value("${payroll.bootstrap-admin.email:admin@payroll.local}")
    private String adminEmail;

    @Value("${payroll.bootstrap-admin.full-name:System HR Admin}")
    private String adminFullName;

    @Value("${payroll.bootstrap-admin.password:}")
    private String adminPassword;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!enabled) {
            return;
        }
        if (userRepo.existsByRole(UserAccount.Role.HR_ADMIN)) {
            return;
        }

        String normalizedEmail = adminEmail.trim().toLowerCase(Locale.ROOT);
        if (normalizedEmail.isBlank() || adminPassword == null || adminPassword.isBlank()) {
            throw new IllegalStateException(
                    "payroll.bootstrap-admin.email and payroll.bootstrap-admin.password must be set when bootstrap-admin is enabled.");
        }
        if (userRepo.existsByEmailIgnoreCase(normalizedEmail)) {
            log.warn("Skipping initial HR_ADMIN bootstrap because email {} already exists.", normalizedEmail);
            return;
        }

        UserAccount admin = UserAccount.builder()
                .email(normalizedEmail)
                .fullName(adminFullName.trim())
                .passwordHash(passwordEncoder.encode(adminPassword))
                .role(UserAccount.Role.HR_ADMIN)
                .build();

        userRepo.save(admin);
        log.info("Bootstrapped initial HR_ADMIN account: {}", normalizedEmail);
    }
}
