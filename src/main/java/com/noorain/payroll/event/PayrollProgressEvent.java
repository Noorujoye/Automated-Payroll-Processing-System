package com.noorain.payroll.event;

import java.util.UUID;

import com.noorain.payroll.dto.payroll.PayrollJobResponse;

public record PayrollProgressEvent(
                UUID jobId,
                PayrollJobResponse snapshot) {
}