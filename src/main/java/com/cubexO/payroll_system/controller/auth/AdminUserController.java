package com.cubexO.payroll_system.controller.auth;

import com.cubexO.payroll_system.dto.ApiResponse;
import com.cubexO.payroll_system.dto.auth.AuthUserResponse;
import com.cubexO.payroll_system.dto.auth.CreateUserRequest;
import com.cubexO.payroll_system.service.auth.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/admin/users")
@RequiredArgsConstructor
public class AdminUserController {

    private final AuthService authService;

    @PostMapping
    @PreAuthorize("hasRole('HR_ADMIN')")
    public ResponseEntity<ApiResponse<AuthUserResponse>> createUser(@Valid @RequestBody CreateUserRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("User account created successfully.", authService.createUserByAdmin(request)));
    }
}
