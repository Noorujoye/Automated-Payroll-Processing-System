package com.cubexO.payroll_system.exception;

import lombok.Getter;

@Getter
public class PayrollRowValidationException extends RuntimeException {

    private final String errorCode;

    public PayrollRowValidationException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }
}
