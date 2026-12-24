package com.cubexO.payroll_system.exception;

public class JobNotFoundException extends ResourceNotFoundException {
    public JobNotFoundException(String message) {
        super(message);
    }
}
