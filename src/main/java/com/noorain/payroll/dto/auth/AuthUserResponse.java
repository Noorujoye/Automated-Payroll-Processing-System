package com.noorain.payroll.dto.auth;

import java.util.UUID;

import com.noorain.payroll.entity.UserAccount.Role;

public record AuthUserResponse(
                String token,
                String tokenType,
                long expiresInMs,
                UUID userId,
                String email,
                String fullName,
                Role role) {
}