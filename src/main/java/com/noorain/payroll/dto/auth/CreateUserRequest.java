package com.noorain.payroll.dto.auth;

import com.noorain.payroll.entity.UserAccount.Role;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateUserRequest(
                @NotBlank @Email @Size(max = 120) String email,
                @NotBlank @Size(max = 120) String fullName,
                @NotBlank @Size(min = 8, max = 64) String password,
                @NotNull Role role) {
}
