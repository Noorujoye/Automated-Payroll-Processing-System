package com.cubexO.payroll_system.exception;

public class DownloadNotReadyException extends RuntimeException {
    public DownloadNotReadyException(String message) {
        super(message);
    }
}
