package com.cubexO.payroll_system.event;

import com.cubexO.payroll_system.dto.PayrollJobResponse;

import java.util.UUID;

public record PayrollProgressEvent(
        UUID jobId,
        PayrollJobResponse snapshot
) {
}