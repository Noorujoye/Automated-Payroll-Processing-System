package com.cubexO.payroll_system.dto.auth;

import com.cubexO.payroll_system.entity.UserAccount.Role;
import java.util.UUID;

public record AuthUserResponse(
        String token,
        String tokenType,
        long expiresInMs,
        UUID userId,
        String email,
        String fullName,
        Role role
) {}