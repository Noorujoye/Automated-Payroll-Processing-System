package com.noorain.payroll.controller.auth;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import com.noorain.payroll.dto.ApiResponse;
import com.noorain.payroll.dto.auth.AuthUserResponse;
import com.noorain.payroll.dto.auth.CreateUserRequest;
import com.noorain.payroll.service.auth.AuthService;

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
