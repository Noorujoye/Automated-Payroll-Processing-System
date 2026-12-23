package com.cubexO.payroll_system.service.auth;

import com.cubexO.payroll_system.dto.auth.*;
import com.cubexO.payroll_system.entity.UserAccount;
import com.cubexO.payroll_system.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserAccountRepository userRepo;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthUserResponse register(RegisterRequest req) {
        if (userRepo.existsByEmailIgnoreCase(req.email())) {
            throw new IllegalArgumentException("Email is already registered: " + req.email());
        }
        UserAccount user = UserAccount.builder()
                .email(req.email().trim().toLowerCase())
                .fullName(req.fullName().trim())
                .passwordHash(passwordEncoder.encode(req.password()))
                .role(req.role() != null ? req.role() : UserAccount.Role.FINANCE_VIEWER)
                .build();
        userRepo.save(user);
        return toResponse(user);
    }

    public AuthUserResponse login(LoginRequest req) {
        UserAccount user = userRepo.findByEmailIgnoreCase(req.email().trim())
                .orElseThrow(() -> new IllegalArgumentException("Invalid email or password."));

        if (!passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw new IllegalArgumentException("Invalid email or password.");
        }
        return toResponse(user);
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