package com.noorain.payroll.service.payroll;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.noorain.payroll.dto.payroll.PayrollJobResponse;
import com.noorain.payroll.entity.PayrollJob;
import com.noorain.payroll.entity.PayrollRecord;
import com.noorain.payroll.entity.PayrollRowError;
import com.noorain.payroll.event.PayrollJobCompletedEvent;
import com.noorain.payroll.event.PayrollProgressEvent;
import com.noorain.payroll.exception.PayrollRowValidationException;
import com.noorain.payroll.metrics.PayrollMetrics;
import com.noorain.payroll.repository.PayrollJobRepository;
import com.noorain.payroll.repository.PayrollRecordRepository;
import com.noorain.payroll.repository.PayrollRowErrorRepository;

import org.apache.commons.csv.CSVRecord;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class PayrollWorkerService {

    private static final int BATCH_SIZE = 250;

    private final PayrollJobRepository jobRepository;
    private final PayrollRecordRepository recordRepository;
    private final PayrollRowErrorRepository errorRepository;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final PayrollCalculating payrollCalculating;
    private final PayrollMetrics payrollMetrics;

    private final Set<UUID> cancelledJobs = ConcurrentHashMap.newKeySet();

    public void requestCancellation(UUID jobId) {
        if (jobId != null) {
            cancelledJobs.add(jobId);
        }
    }

    public boolean isCancellationRequested(UUID jobId) {
        return jobId != null && cancelledJobs.contains(jobId);
    }

    @Async("payrollTaskExecutor")
    public void processPayrollFile(UUID jobId, Path filePath, YearMonth payrollMonth) {
        processPayrollFileInternal(jobId, filePath, payrollMonth);
    }

    void processPayrollFileInternal(UUID jobId, Path filePath, YearMonth payrollMonth) {
        long startNanos = System.nanoTime();

        PayrollJob job = transactionTemplate.execute(status -> {
            PayrollJob loaded = jobRepository.findByIdForUpdate(jobId).orElseThrow();
            if (isCancellationRequested(jobId) || loaded.isCancelRequested()
                    || loaded.getApprovalStatus() == PayrollJob.ApprovalStatus.VOIDED) {
                return null;
            }
            loaded.setJobStatus(PayrollJob.JobStatus.PROCESSING);
            loaded.setStartedAt(LocalDateTime.now());
            return jobRepository.save(loaded);
        });

        if (job == null) {
            cancelledJobs.remove(jobId);
            return;
        }

        int rowNumber = 0;
        int success = 0;
        int failed = 0;

        // Tracks "empId|YYYY-MM" seen earlier inside this same CSV file
        Set<String> seenInFile = new HashSet<>();
        List<RowCandidate> candidateBatch = new ArrayList<>(BATCH_SIZE);
        List<PayrollRowError> errorBatch = new ArrayList<>();

        try (CountingInputStream countingStream = new CountingInputStream(Files.newInputStream(filePath));
                PayrollCsvReader csvReader = new PayrollCsvReader(
                        new InputStreamReader(countingStream, StandardCharsets.UTF_8))) {

            csvReader.validateHeaders(payrollMonth != null);

            // O(1) filesystem stat + single-pass byte tracking avoids parsing the CSV twice
            job.setTotalBytes(Files.size(filePath));
            job.setProcessedBytes(0L);
            job = jobRepository.save(job);

            eventPublisher.publishEvent(new PayrollProgressEvent(jobId, PayrollJobResponse.forStatus(job)));

            for (CSVRecord csvRecord : csvReader.records()) {
                if (isCancelledMidRun(jobId, rowNumber)) {
                    candidateBatch.clear();
                    errorBatch.clear();
                    finalizeCancelled(jobId);
                    return;
                }
                if (csvReader.isBlankRow(csvRecord)) {
                    continue;
                }
                rowNumber++;
                String displayRow = csvReader.getDisplayRow(csvRecord);

                try {
                    PayrollRecord record = validateAndCalculate(csvRecord, csvReader, jobId, payrollMonth);
                    record.setSourceRowNumber(rowNumber);
                    String duplicateKey = record.getEmployeeId() + "|" + record.getPayrollMonth();

                    if (!seenInFile.add(duplicateKey)) {
                        throw new PayrollRowValidationException(
                                "DUPLICATE_IN_FILE",
                                "Duplicate employee " + record.getEmployeeId() + " in " + record.getPayrollMonth());
                    }
                    candidateBatch.add(new RowCandidate(rowNumber, displayRow, record));

                } catch (Exception rowException) {
                    failed++;
                    String errorCode = (rowException instanceof PayrollRowValidationException validationEx)
                            ? validationEx.getErrorCode()
                            : "MALFORMED_ROW";
                    errorBatch.add(
                            buildRowError(
                                    jobId,
                                    rowNumber,
                                    extractEmployeeIdSafely(csvRecord, csvReader),
                                    errorCode,
                                    displayRow,
                                    rowException.getMessage()));
                }
                if (candidateBatch.size() >= BATCH_SIZE || errorBatch.size() >= BATCH_SIZE) {
                    int[] count = flushBatch(jobId, candidateBatch, errorBatch);
                    success += count[0];
                    failed += count[1];
                    if (isCancelledMidRun(jobId, rowNumber)) {
                        finalizeCancelled(jobId);
                        return;
                    }
                    job = updateProgress(job, rowNumber, success, failed, countingStream.getBytesRead());
                }
            }
            if (isCancelledMidRun(jobId, rowNumber)) {
                candidateBatch.clear();
                errorBatch.clear();
                finalizeCancelled(jobId);
                return;
            }
            if (!candidateBatch.isEmpty() || !errorBatch.isEmpty()) {
                int[] counts = flushBatch(jobId, candidateBatch, errorBatch);
                success += counts[0];
                failed += counts[1];
            }
            if (isCancelledMidRun(jobId, rowNumber)) {
                finalizeCancelled(jobId);
                return;
            }
            job = finalizeJob(job, rowNumber, success, failed, startNanos);
        } catch (Exception fatalEx) {
            log.error("Fatal error processing jobId={}", jobId, fatalEx);
            final int recordedSuccess = success;
            final int recordedFailed = failed;

            jobRepository.findById(jobId).ifPresent(freshJob -> {
                freshJob.setJobStatus(PayrollJob.JobStatus.FAILED);
                freshJob.setErrorSummary(truncate("Fatal file error: " + fatalEx.getMessage(), 1000));
                freshJob.setCompletedAt(LocalDateTime.now());
                PayrollJob savedFatal = jobRepository.save(freshJob);
                payrollMetrics.recordRowProcessed("success", recordedSuccess);
                payrollMetrics.recordRowProcessed("failed", recordedFailed);
                payrollMetrics.recordJobDuration(savedFatal.getJobStatus().name(), System.nanoTime() - startNanos);
                eventPublisher.publishEvent(new PayrollProgressEvent(
                        savedFatal.getJobId(), PayrollJobResponse.forStatus(savedFatal)));
                eventPublisher.publishEvent(new PayrollJobCompletedEvent(
                        savedFatal.getJobId(),
                        savedFatal.getPayrollMonth(),
                        savedFatal.getJobStatus(),
                        savedFatal.getTotalRows(),
                        savedFatal.getSuccessCount(),
                        savedFatal.getFailedCount(),
                        savedFatal.getErrorSummary()));
            });
        } finally {
            cancelledJobs.remove(jobId);
        }
    }

    private boolean isCancelledMidRun(UUID jobId, int rowNumber) {
        if (cancelledJobs.contains(jobId)) {
            return true;
        }
        return rowNumber > 0 && (rowNumber % BATCH_SIZE == 0)
                && jobRepository.isCancelRequested(jobId).orElse(false);
    }

    private void finalizeCancelled(UUID jobId) {
        recordRepository.deleteByJobId(jobId);
        errorRepository.deleteByJobId(jobId);
        PayrollJob cancelledJob = transactionTemplate.execute(status -> {
            PayrollJob fresh = jobRepository.findByIdForUpdate(jobId).orElseThrow();
            fresh.setCancelRequested(true);
            fresh.setJobStatus(PayrollJob.JobStatus.FAILED);
            fresh.setApprovalStatus(PayrollJob.ApprovalStatus.VOIDED);
            if (fresh.getVoidedAt() == null) {
                fresh.setVoidedAt(LocalDateTime.now());
            }
            fresh.setCompletedAt(LocalDateTime.now());
            fresh.setSuccessCount(0);
            fresh.setFailedCount(0);
            String hash = fresh.getFileHash();
            if (hash != null && !hash.contains("_CANCELLED_") && !hash.contains("_VOIDED_")) {
                fresh.setFileHash(hash + "_CANCELLED_" + jobId);
            }
            fresh.setErrorSummary("Cancelled by user before completion. Records cleared so you can re-upload.");
            return jobRepository.save(fresh);
        });
        if (cancelledJob != null) {
            eventPublisher.publishEvent(
                    new PayrollProgressEvent(cancelledJob.getJobId(), PayrollJobResponse.forStatus(cancelledJob)));
        }
    }

    private PayrollRowError buildRowError(
            UUID jobId,
            int rowNumber,
            String empId,
            String errorCode,
            String employeeRecordLine,
            String message) {
        return PayrollRowError.builder()
                .jobId(jobId)
                .rowNumber(rowNumber)
                .employeeId(empId == null ? null : truncate(empId, 64))
                .errorCode(truncate(errorCode, 50))
                .rawRowData(truncate(employeeRecordLine, 2000))
                .errorMessage(truncate(message, 500))
                .build();
    }

    private int[] flushBatch(UUID jobId, List<RowCandidate> candidateBatch, List<PayrollRowError> errorBatch) {
        int batchSuccess = 0;
        int batchFailed = 0;

        if (!candidateBatch.isEmpty()) {
            // 1. Check which employees were ALREADY saved by THIS job before a crash/retry
            List<String> allBatchEmpIds = candidateBatch.stream()
                    .map(c -> c.record().getEmployeeId())
                    .toList();
            Set<String> alreadySavedKeys = recordRepository.findSavedKeysForJob(jobId, allBatchEmpIds);
            List<RowCandidate> remainingCandidates = new ArrayList<>(candidateBatch.size());
            for (RowCandidate candidate : candidateBatch) {
                String key = candidate.record().getEmployeeId() + "|" + candidate.record().getPayrollMonth();
                if (alreadySavedKeys.contains(key)) {
                    // Already persisted in a prior attempt of this same job -> count as success,
                    // skip re-insert!
                    batchSuccess++;
                } else {
                    remainingCandidates.add(candidate);
                }
            }

            // 2. For remaining rows, check if ANOTHER job already paid this employee for
            // the same month
            if (!remainingCandidates.isEmpty()) {
                Map<String, List<RowCandidate>> byMonth = remainingCandidates.stream()
                        .collect(Collectors.groupingBy(c -> c.record().getPayrollMonth()));
                List<RowCandidate> toInsert = new ArrayList<>(remainingCandidates.size());

                for (var entry : byMonth.entrySet()) {
                    String month = entry.getKey();
                    List<String> empIds = entry.getValue().stream()
                            .map(c -> c.record().getEmployeeId())
                            .toList();

                    Set<String> alreadyInDb = recordRepository.findExistingEmployeeIds(month, empIds);

                    for (RowCandidate candidate : entry.getValue()) {
                        PayrollRecord record = candidate.record();

                        if (alreadyInDb.contains(record.getEmployeeId())) {
                            batchFailed++;
                            errorBatch.add(buildRowError(jobId, candidate.rowNumber(), record.getEmployeeId(),
                                    "DUPLICATE_IN_MONTH",
                                    candidate.rawLine(),
                                    "Duplicate payroll record for employee " + record.getEmployeeId() + " in "
                                            + month));
                        } else {
                            toInsert.add(candidate);
                        }
                    }
                }

                if (!toInsert.isEmpty()) {
                    try {
                        List<PayrollRecord> records = toInsert.stream().map(RowCandidate::record).toList();
                        transactionTemplate.executeWithoutResult(status -> recordRepository.saveAll(records));
                        batchSuccess += records.size();
                    } catch (DataIntegrityViolationException batchEx) {
                        for (RowCandidate candidate : toInsert) {
                            try {
                                PayrollRecord freshRecord = copyForInsert(candidate.record());
                                transactionTemplate.executeWithoutResult(status -> recordRepository.save(freshRecord));
                                batchSuccess++;
                            } catch (DataIntegrityViolationException rowEx) {
                                batchFailed++;
                                errorBatch.add(buildRowError(jobId, candidate.rowNumber(),
                                        candidate.record().getEmployeeId(),
                                        "DB_CONSTRAINT_VIOLATION",
                                        candidate.rawLine(),
                                        "Duplicate or constraint violation: "
                                                + rowEx.getMostSpecificCause().getMessage()));
                            }
                        }
                    }
                }
            }
        }

        if (!errorBatch.isEmpty()) {
            List<PayrollRowError> errorToSave = new ArrayList<>(errorBatch);
            transactionTemplate.executeWithoutResult(status -> errorRepository.saveAll(errorToSave));
        }

        candidateBatch.clear();
        errorBatch.clear();
        return new int[] { batchSuccess, batchFailed };
    }

    private PayrollRecord copyForInsert(PayrollRecord record) {
        return PayrollRecord.builder()
                .jobId(record.getJobId())
                .sourceRowNumber(record.getSourceRowNumber())
                .employeeId(record.getEmployeeId())
                .employeeName(record.getEmployeeName())
                .payrollMonth(record.getPayrollMonth())
                .monthlySalary(record.getMonthlySalary())
                .workingDays(record.getWorkingDays())
                .presentDays(record.getPresentDays())
                .bonus(record.getBonus())
                .netSalary(record.getNetSalary())
                .build();
    }

    private PayrollRecord validateAndCalculate(
            CSVRecord row,
            PayrollCsvReader csvReader,
            UUID jobId,
            YearMonth requestPayrollMonth) {
        String employeeId = csvReader.getValue(row, "employee_id");
        String employeeName = csvReader.getValue(row, "name");

        if (employeeId.isBlank()) {
            throw new PayrollRowValidationException("MISSING_REQUIRED_FIELD", "employee_id is required.");
        }

        if (employeeName.isBlank()) {
            throw new PayrollRowValidationException("MISSING_REQUIRED_FIELD", "name is required.");
        }

        if (employeeId.length() > 64 || employeeName.length() > 150) {
            throw new PayrollRowValidationException("FIELD_LENGTH_EXCEEDED",
                    "employee_id max 64 chars and name max 150 chars.");
        }

        YearMonth effectiveMonth = requestPayrollMonth;

        if (csvReader.hasColumn("payroll_month")) {
            String csvMonthValue = csvReader.getValue(row, "payroll_month");

            if (!csvMonthValue.isBlank()) {
                YearMonth csvMonth;

                try {
                    csvMonth = YearMonth.parse(csvMonthValue);
                } catch (DateTimeParseException exception) {
                    throw new PayrollRowValidationException(
                            "INVALID_MONTH",
                            "payroll_month must use YYYY-MM format.");
                }

                if (requestPayrollMonth != null && !requestPayrollMonth.equals(csvMonth)) {
                    throw new PayrollRowValidationException(
                            "MONTH_MISMATCH",
                            "CSV payroll_month does not match the job month.");
                }
                effectiveMonth = csvMonth;
            }
        }

        if (effectiveMonth == null) {
            throw new PayrollRowValidationException("MISSING_REQUIRED_FIELD", "payroll_month is required.");
        }

        BigDecimal monthlySalary = parseDecimal(
                csvReader.getValue(row, "monthly_salary"),
                "monthly_salary");
        BigDecimal workingDays = parseDecimal(
                csvReader.getValue(row, "working_days"),
                "working_days");
        BigDecimal presentDays = parseDecimal(
                csvReader.getValue(row, "present_days"),
                "present_days");
        BigDecimal bonus = parseDecimal(
                csvReader.getValue(row, "bonus"),
                "bonus");

        validateValues(monthlySalary, bonus, workingDays, presentDays);

        BigDecimal netSalary = payrollCalculating.calculateNetSalary(monthlySalary, workingDays, presentDays, bonus);

        if (netSalary.compareTo(new BigDecimal("10000000000")) >= 0) {
            throw new PayrollRowValidationException("LIMIT_EXCEEDED", "net_salary exceeds allowed limit.");
        }

        return PayrollRecord.builder()
                .jobId(jobId)
                .employeeId(employeeId)
                .employeeName(employeeName)
                .payrollMonth(effectiveMonth.toString())
                .monthlySalary(monthlySalary.setScale(2, RoundingMode.HALF_UP))
                .workingDays(workingDays)
                .presentDays(presentDays)
                .bonus(bonus.setScale(2, RoundingMode.HALF_UP))
                .netSalary(netSalary)
                .build();
    }

    private String extractEmployeeIdSafely(
            CSVRecord row,
            PayrollCsvReader csvReader) {
        try {
            String employeeId = csvReader.getValue(row, "employee_id");
            return employeeId.isBlank() ? null : employeeId;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private PayrollJob updateProgress(PayrollJob job, int processed, int success, int failed, long bytesRead) {
        job.setProcessedRows(processed);
        job.setSuccessCount(success);
        job.setFailedCount(failed);
        job.setProcessedBytes(bytesRead);
        PayrollJob saved = jobRepository.save(job);
        eventPublisher.publishEvent(new PayrollProgressEvent(saved.getJobId(), PayrollJobResponse.forStatus(saved)));
        return saved;
    }

    private PayrollJob finalizeJob(PayrollJob job, int totalRows, int success, int failed, long startNanos) {
        job.setTotalRows(totalRows);
        job.setProcessedRows(totalRows);
        job.setSuccessCount(success);
        job.setFailedCount(failed);
        job.setProcessedBytes(job.getTotalBytes());
        job.setCompletedAt(LocalDateTime.now());

        if (totalRows == 0) {
            job.setJobStatus(PayrollJob.JobStatus.FAILED);
            job.setErrorSummary("CSV file contains no employee records.");
        } else if (success == 0) {
            job.setJobStatus(PayrollJob.JobStatus.FAILED);
            job.setErrorSummary("All " + totalRows + " rows failed validation.");
        } else if (failed > 0) {
            job.setJobStatus(PayrollJob.JobStatus.PARTIAL);
            job.setErrorSummary(failed + " of " + totalRows + " rows failed validation.");
        } else {
            job.setJobStatus(PayrollJob.JobStatus.COMPLETED);
            job.setErrorSummary("All " + totalRows + " rows processed successfully.");
        }

        PayrollJob saved = jobRepository.save(job);
        payrollMetrics.recordRowProcessed("success", success);
        payrollMetrics.recordRowProcessed("failed", failed);
        payrollMetrics.recordJobDuration(saved.getJobStatus().name(), System.nanoTime() - startNanos);
        eventPublisher.publishEvent(new PayrollProgressEvent(saved.getJobId(), PayrollJobResponse.forStatus(saved)));
        eventPublisher.publishEvent(new PayrollJobCompletedEvent(
                saved.getJobId(),
                saved.getPayrollMonth(),
                saved.getJobStatus(),
                saved.getTotalRows(),
                saved.getSuccessCount(),
                saved.getFailedCount(),
                saved.getErrorSummary()));

        return saved;
    }

    private String truncate(String value, int maxLen) {
        if (value == null)
            return "";
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private void validateValues(BigDecimal monthlySalary, BigDecimal bonus,
            BigDecimal workingDays, BigDecimal presentDays) {
        if (isNegative(monthlySalary)) {
            throw new PayrollRowValidationException("NEGATIVE_AMOUNT", "monthly_salary cannot be negative");
        }
        if (isNegative(bonus)) {
            throw new PayrollRowValidationException("NEGATIVE_AMOUNT", "bonus cannot be negative");
        }
        if (!isPositive(workingDays)) {
            throw new PayrollRowValidationException("INVALID_ATTENDANCE_DAYS",
                    "working_days must be greater than zero");
        }
        if (isNegative(presentDays)) {
            throw new PayrollRowValidationException("INVALID_ATTENDANCE_DAYS", "present_days cannot be negative");
        }
        if (presentDays.compareTo(workingDays) > 0) {
            throw new PayrollRowValidationException("INVALID_ATTENDANCE_DAYS",
                    "present_days cannot exceed working_days");
        }
    }

    private boolean isNegative(BigDecimal value) {
        return value == null || value.compareTo(BigDecimal.ZERO) < 0;
    }

    private boolean isPositive(BigDecimal value) {
        return value != null && value.compareTo(BigDecimal.ZERO) > 0;
    }

    private static final class CountingInputStream extends FilterInputStream {
        private long bytesRead;

        CountingInputStream(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value != -1) {
                bytesRead++;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int off, int len) throws IOException {
            int count = super.read(buffer, off, len);
            if (count > 0) {
                bytesRead += count;
            }
            return count;
        }

        long getBytesRead() {
            return bytesRead;
        }
    }

    private BigDecimal parseDecimal(String value, String columnName) {
        try {
            if (value.length() > 20 || !value.matches("[+-]?\\d+(\\.\\d{1,2})?")) {
                throw new NumberFormatException();
            }
            BigDecimal number = new BigDecimal(value);
            BigDecimal limit = columnName.endsWith("_days")
                    ? new BigDecimal("1000")
                    : new BigDecimal("10000000000");
            if (number.abs().compareTo(limit) >= 0) {
                throw new NumberFormatException();
            }
            return number;
        } catch (NumberFormatException exception) {
            throw new PayrollRowValidationException("INVALID_NUMBER_FORMAT",
                    columnName + " must contain a valid number (max 2 decimals).");
        }
    }

    private record RowCandidate(int rowNumber, String rawLine, PayrollRecord record) {
    }

}
