package com.cubexO.payroll_system.service;

import com.cubexO.payroll_system.dto.PayrollJobResponse;
import com.cubexO.payroll_system.dto.PayrollJobResultsResponse;
import com.cubexO.payroll_system.dto.PayrollJobSummaryResponse;
import com.cubexO.payroll_system.dto.PayrollRecordDownloadRow;
import com.cubexO.payroll_system.entity.PayrollJob;
import com.cubexO.payroll_system.entity.PayrollRecord;
import com.cubexO.payroll_system.entity.PayrollRowError;
import com.cubexO.payroll_system.exception.JobNotFoundException;
import com.cubexO.payroll_system.exception.WrongFileTypeException;
import com.cubexO.payroll_system.repository.PayrollJobRepository;
import com.cubexO.payroll_system.repository.PayrollRecordRepository;
import com.cubexO.payroll_system.repository.PayrollRowErrorRepository;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.*;

@Service
@RequiredArgsConstructor
public class PayrollService {

    private final PayrollJobRepository jobRepository;
    private final PayrollWorkerService workerService;
    private final PayrollRecordRepository recordRepository;
    private final PayrollRowErrorRepository errorRepository;

    private static final int DOWNLOAD_BATCH_SIZE = 1_000;

    private static final Set<String> ALLOWED_MIME_TYPES = Set.of(
            "text/csv",
            "application/vnd.ms-excel",
            "text/plain"
    );
    private static final Path UPLOAD_DIR = Paths.get("uploads/payroll");


    public PayrollJobResponse initiatePayrollUpload(MultipartFile file, YearMonth payrollMonth) {

        // 1. Validate file type, headers, and resolve month
        YearMonth effectiveMonth = validateCSV(file, payrollMonth);

        // 2. Compute SHA-256 hash directly from stream BEFORE writing to disk
        String fileHash = computeFileHash(file, effectiveMonth);

        // 3. Idempotency check in DB before any disk I/O
        Optional<PayrollJob> existingJob = jobRepository.findByFileHash(fileHash);
        if (existingJob.isPresent() && existingJob.get().getJobStatus() != PayrollJob.JobStatus.FAILED) {
            return PayrollJobResponse.forUpload(existingJob.get(), true);
        }

        Path savedPath = null;
        try {
            // 4. Archive failed job's hash if this is a retry
            if (existingJob.isPresent()) {
                PayrollJob failedJob = existingJob.get();
                failedJob.setFileHash(fileHash + "_FAILED_" + failedJob.getJobId());
                jobRepository.saveAndFlush(failedJob);
            }

            // 5. Save file to disk now that we know it's valid and non-duplicate
            Files.createDirectories(UPLOAD_DIR);
            UUID jobId = UUID.randomUUID();
            Path normalizedBaseDir = UPLOAD_DIR.toAbsolutePath().normalize();
            savedPath = normalizedBaseDir.resolve(jobId + "_" + effectiveMonth + ".csv");

            try (InputStream inputStream = file.getInputStream()) {
                Files.copy(inputStream, savedPath, StandardCopyOption.REPLACE_EXISTING);
            }

            // 6. Save job metadata to DB
            PayrollJob job = PayrollJob.builder()
                    .jobId(jobId)
                    .payrollMonth(effectiveMonth.toString())
                    .totalRows(0)
                    .fileHash(fileHash)
                    .filePath(savedPath.toString())
                    .jobStatus(PayrollJob.JobStatus.QUEUED)
                    .build();

            jobRepository.save(job);

            // 7. Trigger async worker
            workerService.processPayrollFile(jobId, savedPath, effectiveMonth);
            return PayrollJobResponse.forUpload(job, false);
        } catch (DataIntegrityViolationException raceException) {
            deleteQuietly(savedPath);
            PayrollJob winningJob = jobRepository.findByFileHash(fileHash)
                    .orElseThrow(() -> raceException);
            return PayrollJobResponse.forUpload(winningJob, true);
        } catch (IOException e) {
            deleteQuietly(savedPath);
            throw new RuntimeException("Failed to process payroll upload file", e);
        }
    }

    private YearMonth validateCSV(
            MultipartFile file,
            YearMonth requestMonth
    ) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file is empty or missing.");
        }

        String fileName = file.getOriginalFilename();
        String contentType = file.getContentType();

        boolean hasCsvExtension = fileName != null
                && fileName.toLowerCase(Locale.ROOT).endsWith(".csv");

        boolean hasAllowedContentType = contentType != null
                && ALLOWED_MIME_TYPES.contains(
                contentType.toLowerCase(Locale.ROOT)
        );

        if (!hasCsvExtension && !hasAllowedContentType) {
            throw new WrongFileTypeException("File type must be CSV.");
        }

        try (
                InputStream input = file.getInputStream();
                InputStreamReader inputReader =
                        new InputStreamReader(input, StandardCharsets.UTF_8);
                PayrollCsvReader csvReader =
                        new PayrollCsvReader(inputReader)
        ) {
            csvReader.validateHeaders(requestMonth != null);

            // The request month is the chosen month.
            if (requestMonth != null) {
                return requestMonth;
            }

            // No request month: find it in the first nonblank data row.
            for (CSVRecord row : csvReader.records()) {
                if (csvReader.isBlankRow(row)) {
                    continue;
                }

                String monthValue = csvReader.getValue(row, "payroll_month");

                if (monthValue.isBlank()) {
                    continue;
                }

                try {
                    return YearMonth.parse(monthValue);
                } catch (DateTimeParseException exception) {
                    throw new IllegalArgumentException(
                            "payroll_month must use YYYY-MM format."
                    );
                }
            }

            throw new IllegalArgumentException(
                    "No payroll month was provided in the request or CSV data."
            );
        } catch (IOException exception) {
            throw new IllegalArgumentException(
                    "Could not read the uploaded CSV file.",
                    exception
            );
        }
    }

    private String computeFileHash(MultipartFile file, YearMonth payrollMonth) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream is = file.getInputStream();
                 DigestInputStream dis = new DigestInputStream(is, digest)) {
                dis.transferTo(OutputStream.nullOutputStream());
            }
            String monthKey = (payrollMonth != null) ? payrollMonth.toString() : "CSV_EMBEDDED";
            digest.update(monthKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception e) {
            throw new RuntimeException("Failed to recompute hash", e);
        }
    }

    public PayrollJobResponse getJobStatus(UUID jobId) {

        PayrollJob job = jobRepository.findById(jobId).orElseThrow(
                () -> new JobNotFoundException("Payroll job not found: " + jobId));

        return PayrollJobResponse.forStatus(job);
    }

    private void deleteQuietly(Path path) {
        if (path != null) {
            try { Files.deleteIfExists(path);
            } catch (IOException ignored) {}
        }
    }

    @Transactional(readOnly = true)
    public PayrollJobResultsResponse getJobResults(UUID jobId, int page, int size) {

        PayrollJob existingJob = jobRepository.findById(jobId).orElseThrow(
                () -> new JobNotFoundException("Payroll job not found: " + jobId)
        );

        int safePage = Math.max(0 , page);
        int safeSize = Math.min(Math.max(1, size), 50);

        Pageable pageable = PageRequest.of(safePage, safeSize);

        Page<PayrollRecord> recordPage = recordRepository.findByJobIdOrderByIdAsc(jobId, pageable);
        Page<PayrollRowError> errorPage = errorRepository.findByJobIdOrderByRowNumberAsc(jobId, pageable);

        return PayrollJobResultsResponse.of(existingJob, recordPage, errorPage);
    }

    public void writeSuccessfulResultsCsv(UUID jobId, OutputStream output)
            throws IOException {

        if (!jobRepository.existsById(jobId)) {
            throw new JobNotFoundException("Payroll job not found: " + jobId);
        }

        Pageable batchSize = PageRequest.of(0, DOWNLOAD_BATCH_SIZE);
        Long lastId = 0L;

        BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(output, StandardCharsets.UTF_8)
        );

        CSVPrinter csvPrinter =
                     new CSVPrinter(writer, CSVFormat.DEFAULT);

            csvPrinter.printRecord(
                    "employee_id",
                    "employee_name",
                    "payroll_month",
                    "monthly_salary",
                    "working_days",
                    "present_days",
                    "bonus",
                    "net_salary"
            );

            while (true) {
                List<PayrollRecordDownloadRow> rows =
                        recordRepository.findDownloadBatch(
                                jobId,
                                lastId,
                                batchSize
                        );

                if (rows.isEmpty()) {
                    break;
                }

                for (PayrollRecordDownloadRow row : rows) {
                    csvPrinter.printRecord(
                            row.employeeId(),
                            row.employeeName(),
                            row.payrollMonth(),
                            row.monthlySalary(),
                            row.workingDays(),
                            row.presentDays(),
                            row.bonus(),
                            row.netSalary()
                    );

                    lastId = row.id();
                }
                // Send this batch before reading the next one.
                csvPrinter.flush();
            }
    }

    @PostConstruct
    @Transactional
    public void recoverInterruptedJobsOnStartup() {
        List<PayrollJob> interrupted = jobRepository.findByJobStatusIn(
                List.of(PayrollJob.JobStatus.PROCESSING, PayrollJob.JobStatus.QUEUED)
        );
        if (!interrupted.isEmpty()) {
            for (PayrollJob job : interrupted) {
                job.setJobStatus(PayrollJob.JobStatus.FAILED);
                job.setErrorSummary("Job interrupted by server restart. Safe to retry without duplicating saved records.");
                job.setCompletedAt(LocalDateTime.now());
            }
            jobRepository.saveAll(interrupted);
        }
    }

    @Transactional
    public PayrollJobResponse retryJob(UUID jobId) {
        // Pessimistic lock prevents concurrent retry race conditions
        PayrollJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new JobNotFoundException("Payroll job not found: " + jobId));

        if (job.getJobStatus() != PayrollJob.JobStatus.FAILED
                && job.getJobStatus() != PayrollJob.JobStatus.PARTIAL) {
            throw new IllegalStateException("Only FAILED or PARTIAL jobs can be retried. Current status: " + job.getJobStatus());
        }

        Path filePath = Paths.get(job.getFilePath());
        if (!Files.exists(filePath)) {
            throw new IllegalStateException("Original uploaded CSV file is no longer available on disk for retry. upload again");
        }

        // Clear previous row errors so retry produces a fresh error report
        errorRepository.deleteByJobId(jobId);

        job.setJobStatus(PayrollJob.JobStatus.QUEUED);
        job.setProcessedRows(0);
        job.setSuccessCount(0);
        job.setFailedCount(0);
        job.setErrorSummary("Retry queued...");
        job.setStartedAt(null);
        job.setCompletedAt(null);
        jobRepository.save(job);


        YearMonth month = YearMonth.parse(job.getPayrollMonth());

        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        workerService.processPayrollFile(jobId, filePath, month);
                    }
                }
        );

        return PayrollJobResponse.forUpload(job, false);
    }

    @Transactional(readOnly = true)
    public PayrollJobSummaryResponse getJobSummary(UUID jobId) {
        if (!jobRepository.existsById(jobId)) {
            throw new JobNotFoundException("Payroll job not found: " + jobId);
        }
        return recordRepository.calculateJobSummary(jobId);
    }
}
