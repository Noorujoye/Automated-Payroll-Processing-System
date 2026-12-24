package com.cubexO.payroll_system.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class PayrollMetrics {

    private final MeterRegistry meterRegistry;

    public PayrollMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void recordUpload(String outcome) {
        Counter.builder("payroll.jobs.uploaded")
                .description("Number of payroll CSV upload attempts by outcome")
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();
    }

    public void recordRowProcessed(String outcome, int count) {
        if (count <= 0) {
            return;
        }
        Counter.builder("payroll.rows.processed")
                .description("Total payroll CSV rows processed by outcome")
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment(count);
    }

    public void recordJobDuration(String status, long durationNanos) {
        meterRegistry.timer("payroll.job.duration", "status", status)
                .record(Duration.ofNanos(Math.max(0L, durationNanos)));
    }

    public void recordJobApproved() {
        Counter.builder("payroll.jobs.approved")
                .description("Number of payroll jobs approved")
                .register(meterRegistry)
                .increment();
    }

    public void recordJobVoided() {
        Counter.builder("payroll.jobs.voided")
                .description("Number of payroll jobs voided")
                .register(meterRegistry)
                .increment();
    }
}
