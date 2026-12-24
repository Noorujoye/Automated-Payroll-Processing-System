package com.noorain.payroll.exception;

public class JobNotFoundException extends ResourceNotFoundException {
    public JobNotFoundException(String message) {
        super(message);
    }
}
