package com.cubexO.payroll_system.service.auth;

import com.cubexO.payroll_system.dto.auth.*;
import com.cubexO.payroll_system.entity.UserAccount;
import com.cubexO.payroll_system.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserAccountRepository userRepo;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    @Transactional
    public AuthUserResponse register(RegisterRequest req) {
        // Public self-registration is strictly locked to least-privilege FINANCE_VIEWER.
        return createAccount(req.email(), req.fullName(), req.password(), UserAccount.Role.FINANCE_VIEWER);
    }

    @Transactional
    public AuthUserResponse createUserByAdmin(CreateUserRequest req) {
        return createAccount(req.email(), req.fullName(), req.password(), req.role());
    }

    @Transactional(readOnly = true)
    public AuthUserResponse login(LoginRequest req) {
        String normalizedEmail = normalizeEmail(req.email());
        UserAccount user = userRepo.findByEmailIgnoreCase(normalizedEmail)
                .orElseThrow(() -> new BadCredentialsException("Invalid email or password."));

        if (!passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw new BadCredentialsException("Invalid email or password.");
        }
        return toResponse(user);
    }

    private AuthUserResponse createAccount(
            String rawEmail,
            String rawFullName,
            String rawPassword,
            UserAccount.Role assignedRole) {

        String normalizedEmail = normalizeEmail(rawEmail);
        if (userRepo.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new IllegalStateException("Email is already registered: " + normalizedEmail);
        }

        UserAccount user = UserAccount.builder()
                .email(normalizedEmail)
                .fullName(rawFullName.trim())
                .passwordHash(passwordEncoder.encode(rawPassword))
                .role(assignedRole)
                .build();

        try {
            userRepo.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            throw new IllegalStateException("Email is already registered: " + normalizedEmail, ex);
        }

        return toResponse(user);
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private AuthUserResponse toResponse(UserAccount user) {
        return new AuthUserResponse(
                jwtService.generateToken(user),
                "Bearer",
                jwtService.getExpirationMs(),
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                user.getRole()
        );
    }
}
