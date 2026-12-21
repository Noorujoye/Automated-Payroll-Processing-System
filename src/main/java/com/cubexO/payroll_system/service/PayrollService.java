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
import com.cubexO.payroll_system.service.cache.PayrollCacheService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.springframework.beans.factory.annotation.Value;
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
    private final PayrollCacheService cacheService;

    @Value("${DOWNLOAD_BATCH_SIZE:1000}")
    private int DOWNLOAD_BATCH_SIZE;

    @Value("${payroll.recover-on-startup:true}")
    private boolean recoverOnStartup;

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
        if (existingJob.isPresent()) {
            return PayrollJobResponse.forUpload(existingJob.get(), true);
        }
        Path savedPath = null;
        try {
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

    @Transactional(readOnly = true)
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

        try(CSVPrinter csvPrinter =
                     new CSVPrinter(writer, CSVFormat.DEFAULT)) {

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
                            safeCsvCell(row.employeeId()),
                            safeCsvCell(row.employeeName()),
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
    }


    @PostConstruct
    @Transactional
    public void recoverInterruptedJobsOnStartup() {

        if (!recoverOnStartup) return;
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
        cacheService.evictSummary(jobId);
        // Pessimistic lock prevents concurrent retry race conditions

        PayrollJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new JobNotFoundException("Payroll job not found: " + jobId));
        if (job.getApprovalStatus() == PayrollJob.ApprovalStatus.VOIDED) throw new IllegalStateException("Voided job cannot be retried.");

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
        PayrollJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new JobNotFoundException("Payroll job not found: " + jobId));

        boolean cacheable = (job.getJobStatus() == PayrollJob.JobStatus.COMPLETED
                || job.getJobStatus() == PayrollJob.JobStatus.PARTIAL)
                && job.getApprovalStatus() != PayrollJob.ApprovalStatus.VOIDED;

        if (cacheable) {
            Optional<PayrollJobSummaryResponse> cached = cacheService.getCachedSummary(jobId);
            if (cached.isPresent()) {
                return cached.get();
            }
        }

        PayrollJobSummaryResponse summary = recordRepository.calculateJobSummary(jobId);
        if (cacheable) {
            cacheService.cacheSummary(jobId, summary);
        }
        return summary;
    }

    private String safeCsvCell(String value) {
        if (value == null || value.isEmpty()) return "";
        char first = value.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'" + value;
        }
        return value;
    }

    @Transactional(readOnly = true)
    public Page<PayrollJobResponse> listJobs(YearMonth month, PayrollJob.JobStatus status, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 50);
        Pageable pageable = PageRequest.of(safePage, safeSize);

        Page<PayrollJob> jobs;
        if (month != null && status != null) {
            jobs = jobRepository.findByPayrollMonthAndJobStatusOrderByCreatedAtDesc(month.toString(), status, pageable);
        } else if (month != null) {
            jobs = jobRepository.findByPayrollMonthOrderByCreatedAtDesc(month.toString(), pageable);
        } else if (status != null) {
            jobs = jobRepository.findByJobStatusOrderByCreatedAtDesc(status, pageable);
        } else {
            jobs = jobRepository.findAllByOrderByCreatedAtDesc(pageable);
        }

        return jobs.map(PayrollJobResponse::forStatus);
    }

    @Transactional(readOnly = true)
    public PayrollJobResultsResponse getJobResults(UUID jobId, String search, int page, int size) {
        PayrollJob existingJob = jobRepository.findById(jobId)
                .orElseThrow(() -> new JobNotFoundException("Payroll job not found: " + jobId));

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 50);
        Pageable pageable = PageRequest.of(safePage, safeSize);

        boolean hasSearch = search != null && !search.isBlank();
        String trimmed = hasSearch ? search.trim() : null;

        Page<PayrollRecord> recordPage = hasSearch
                ? recordRepository.searchByJobId(jobId, trimmed, pageable)
                : recordRepository.findByJobIdOrderByIdAsc(jobId, pageable);

        Page<PayrollRowError> errorPage = hasSearch
                ? errorRepository.searchByJobId(jobId, trimmed, pageable)
                : errorRepository.findByJobIdOrderByRowNumberAsc(jobId, pageable);

        return PayrollJobResultsResponse.of(existingJob, recordPage, errorPage);
    }

    public void writeErrorResultsCsv(UUID jobId, OutputStream output) throws IOException {
        if (!jobRepository.existsById(jobId)) {
            throw new JobNotFoundException("Payroll job not found: " + jobId);
        }

        Pageable batchSize = PageRequest.of(0, DOWNLOAD_BATCH_SIZE);
        Long lastId = 0L;

        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
        try (CSVPrinter csvPrinter = new CSVPrinter(writer, CSVFormat.DEFAULT)) {
            csvPrinter.printRecord("row_number", "employee_id", "error_message", "raw_row_data");

            while (true) {
                List<PayrollRowError> errors = errorRepository.findErrorDownloadBatch(jobId, lastId, batchSize);
                if (errors.isEmpty()) break;

                for (PayrollRowError err : errors) {
                    csvPrinter.printRecord(
                            err.getRowNumber(),
                            safeCsvCell(err.getEmployeeId()),
                            safeCsvCell(err.getErrorMessage()),
                            safeCsvCell(err.getRawRowData())
                    );
                    lastId = err.getId();
                }
                csvPrinter.flush();
            }
        }
    }

    @Transactional
    public PayrollJobResponse approveJob(UUID jobId) {
        PayrollJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new JobNotFoundException("Payroll job not found: " + jobId));

        if (job.getApprovalStatus() == PayrollJob.ApprovalStatus.APPROVED) {
            throw new IllegalStateException("Payroll job is already approved.");
        }
        if (job.getApprovalStatus() == PayrollJob.ApprovalStatus.VOIDED) {
            throw new IllegalStateException("Voided payroll job cannot be approved.");
        }
        if ((job.getJobStatus() != PayrollJob.JobStatus.COMPLETED && job.getJobStatus() != PayrollJob.JobStatus.PARTIAL)
                || job.getSuccessCount() <= 0) {
            throw new IllegalStateException("Only finished jobs with successful records can be approved.");
        }

        job.setApprovalStatus(PayrollJob.ApprovalStatus.APPROVED);
        return PayrollJobResponse.forStatus(jobRepository.save(job));
    }

    @Transactional
    public PayrollJobResponse voidJob(UUID jobId) {
        cacheService.evictSummary(jobId);
        PayrollJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new JobNotFoundException("Payroll job not found: " + jobId));

        if (job.getApprovalStatus() == PayrollJob.ApprovalStatus.APPROVED) {
            throw new IllegalStateException("Approved payroll cannot be voided.");
        }
        if (job.getApprovalStatus() == PayrollJob.ApprovalStatus.VOIDED) {
            throw new IllegalStateException("Payroll job is already voided.");
        }
        if (job.getJobStatus() == PayrollJob.JobStatus.QUEUED || job.getJobStatus() == PayrollJob.JobStatus.PROCESSING) {
            throw new IllegalStateException("Wait for processing to finish before voiding.");
        }

        recordRepository.deleteByJobId(jobId);
        errorRepository.deleteByJobId(jobId);

        job.setApprovalStatus(PayrollJob.ApprovalStatus.VOIDED);
        job.setFileHash(job.getFileHash() + "_VOIDED_" + job.getJobId());
        job.setErrorSummary("Payroll job voided. Records cleared for re-upload.");
        return PayrollJobResponse.forStatus(jobRepository.save(job));
    }
}
