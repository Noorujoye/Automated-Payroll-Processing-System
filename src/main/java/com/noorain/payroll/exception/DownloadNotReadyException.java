package com.noorain.payroll.exception;

public class DownloadNotReadyException extends RuntimeException {
    public DownloadNotReadyException(String message) {
        super(message);
    }
}
