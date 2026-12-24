package com.cubexO.payroll_system.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

@Component("payrollStorage")
public class PayrollStorageHealthIndicator implements HealthIndicator {

    private final Path uploadDir;

    public PayrollStorageHealthIndicator(@Value("${payroll.upload-dir:uploads/payroll}") String uploadDir) {
        this.uploadDir = Paths.get(uploadDir).toAbsolutePath().normalize();
    }

    @Override
    public Health health() {
        try {
            Files.createDirectories(uploadDir);
            if (!Files.isDirectory(uploadDir) || !Files.isWritable(uploadDir)) {
                return Health.down()
                        .withDetail("uploadDir", uploadDir.toString())
                        .withDetail("reason", "Upload directory is not writable")
                        .build();
            }
            return Health.up()
                    .withDetail("uploadDir", uploadDir.toString())
                    .withDetail("writable", true)
                    .build();
        } catch (IOException ex) {
            return Health.down(ex)
                    .withDetail("uploadDir", uploadDir.toString())
                    .build();
        }
    }
}
