package com.cubexO.payroll_system.dto.auth;

import com.cubexO.payroll_system.entity.UserAccount.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Email String email,
        @NotBlank String fullName,
        @NotBlank @Size(min = 6, max = 64) String password,
        Role role
) {}