package com.noorain.payroll.service.payroll;

import lombok.RequiredArgsConstructor;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import com.noorain.payroll.dto.payroll.PayrollJobResponse;
import com.noorain.payroll.dto.payroll.PayrollJobResultsResponse;
import com.noorain.payroll.dto.payroll.PayrollJobSummaryResponse;
import com.noorain.payroll.dto.payroll.PayrollRecordDownloadRow;
import com.noorain.payroll.entity.PayrollJob;
import com.noorain.payroll.entity.PayrollRecord;
import com.noorain.payroll.entity.PayrollRowError;
import com.noorain.payroll.event.PayrollProgressEvent;
import com.noorain.payroll.exception.JobNotFoundException;
import com.noorain.payroll.exception.MakerCheckerViolationException;
import com.noorain.payroll.exception.WrongFileTypeException;
import com.noorain.payroll.metrics.PayrollMetrics;
import com.noorain.payroll.repository.PayrollJobRepository;
import com.noorain.payroll.repository.PayrollRecordRepository;
import com.noorain.payroll.repository.PayrollRowErrorRepository;
import com.noorain.payroll.service.cache.PayrollCacheService;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
    private final TransactionTemplate transactionTemplate;
    private final PayrollMetrics payrollMetrics;
    private final ApplicationEventPublisher eventPublisher;

    @Value("${DOWNLOAD_BATCH_SIZE:1000}")
    private int DOWNLOAD_BATCH_SIZE;

    @Value("${payroll.upload-dir:uploads/payroll}")
    private String uploadDir;

    @Value("${payroll.security.enforce-maker-checker:true}")
    private boolean enforceMakerChecker;

    private static final Set<String> ALLOWED_MIME_TYPES = Set.of(
            "text/csv",
            "application/vnd.ms-excel",
            "text/plain");

    public PayrollJobResponse initiatePayrollUpload(MultipartFile file, YearMonth payrollMonth) {

        if (file == null || file.isEmpty()) {
            payrollMetrics.recordUpload("invalid");
            throw new IllegalArgumentException("Uploaded file is empty or missing.");
        }
        try {
            validateFileType(file);
        } catch (WrongFileTypeException ex) {
            payrollMetrics.recordUpload("invalid");
            throw ex;
        }

        Path normalizedBaseDir = Paths.get(uploadDir).toAbsolutePath().normalize();
        Path stagingPath = null;
        Path finalPath = null;
        String fileHash = null;
        UUID jobId = UUID.randomUUID();
        boolean jobPersisted = false;

        try {
            Files.createDirectories(normalizedBaseDir);
            stagingPath = normalizedBaseDir.resolve(".staging-" + jobId + ".csv");

            // Single pass over the uploaded stream: copy to staging file while computing
            // SHA-256
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream inputStream = file.getInputStream();
                    DigestInputStream digestStream = new DigestInputStream(inputStream, digest)) {
                Files.copy(digestStream, stagingPath, StandardCopyOption.REPLACE_EXISTING);
            }

            // Validate only headers + first non-blank row from disk (reads ~KB, not entire
            // file)
            YearMonth effectiveMonth = validateCsvHeadersAndResolveMonth(stagingPath, payrollMonth);

            digest.update(effectiveMonth.toString().getBytes(StandardCharsets.UTF_8));
            fileHash = HexFormat.of().formatHex(digest.digest());

            Optional<PayrollJob> existingJob = jobRepository.findByFileHash(fileHash);
            if (existingJob.isPresent()) {
                payrollMetrics.recordUpload("duplicate");
                return PayrollJobResponse.forUpload(existingJob.get(), true);
            }

            finalPath = normalizedBaseDir.resolve(jobId + "_" + effectiveMonth + ".csv");
            Files.move(stagingPath, finalPath, StandardCopyOption.REPLACE_EXISTING);
            stagingPath = null;

            PayrollJob job = PayrollJob.builder()
                    .jobId(jobId)
                    .payrollMonth(effectiveMonth.toString())
                    .totalRows(0)
                    .fileHash(fileHash)
                    .filePath(finalPath.toString())
                    .jobStatus(PayrollJob.JobStatus.QUEUED)
                    .createdBy(currentActorEmail())
                    .build();

            jobRepository.save(job);
            jobPersisted = true;

            workerService.processPayrollFile(jobId, finalPath, effectiveMonth);
            payrollMetrics.recordUpload("accepted");
            return PayrollJobResponse.forUpload(job, false);
        } catch (DataIntegrityViolationException raceException) {
            deleteQuietly(finalPath);
            if (fileHash == null) {
                throw raceException;
            }
            payrollMetrics.recordUpload("duplicate");
            PayrollJob winningJob = jobRepository.findByFileHash(fileHash)
                    .orElseThrow(() -> raceException);
            return PayrollJobResponse.forUpload(winningJob, true);
        } catch (TaskRejectedException rejectedEx) {
            deleteQuietly(finalPath);
            if (jobPersisted) {
                jobRepository.deleteById(jobId);
            }
            payrollMetrics.recordUpload("rejected_queue_full");
            throw rejectedEx;
        } catch (IOException | NoSuchAlgorithmException e) {
            deleteQuietly(finalPath);
            if (jobPersisted) {
                jobRepository.deleteById(jobId);
            }
            payrollMetrics.recordUpload("error");
            throw new RuntimeException("Failed to process payroll upload file", e);
        } catch (RuntimeException e) {
            deleteQuietly(finalPath);
            if (jobPersisted) {
                jobRepository.deleteById(jobId);
            }
            payrollMetrics.recordUpload("invalid");
            throw e;
        } finally {
            deleteQuietly(stagingPath);
        }
    }

    private void validateFileType(MultipartFile file) {
        String fileName = file.getOriginalFilename();
        String contentType = file.getContentType();

        boolean hasCsvExtension = fileName != null
                && fileName.toLowerCase(Locale.ROOT).endsWith(".csv");

        boolean hasAllowedContentType = contentType != null
                && ALLOWED_MIME_TYPES.contains(
                        contentType.toLowerCase(Locale.ROOT));

        if (!hasCsvExtension && !hasAllowedContentType) {
            throw new WrongFileTypeException("File type must be CSV.");
        }
    }

    private YearMonth validateCsvHeadersAndResolveMonth(
            Path filePath,
            YearMonth requestMonth) {
        try (PayrollCsvReader csvReader = new PayrollCsvReader(filePath)) {
            csvReader.validateHeaders(requestMonth != null);

            if (requestMonth != null) {
                return requestMonth;
            }

            // No request month: inspect only until the first non-blank data row.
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
                            "payroll_month must use YYYY-MM format.");
                }
            }

            throw new IllegalArgumentException(
                    "No payroll month was provided in the request or CSV data.");
        } catch (IOException exception) {
            throw new IllegalArgumentException(
                    "Could not read the uploaded CSV file.",
                    exception);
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
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }

    public void writeSuccessfulResultsCsv(UUID jobId, OutputStream output)
            throws IOException {

        if (!jobRepository.existsById(jobId)) {
            throw new JobNotFoundException("Payroll job not found: " + jobId);
        }

        Pageable batchSize = PageRequest.of(0, DOWNLOAD_BATCH_SIZE);
        Long lastId = Long.MIN_VALUE;

        BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(output, StandardCharsets.UTF_8));

        try (CSVPrinter csvPrinter = new CSVPrinter(writer, CSVFormat.DEFAULT)) {

            csvPrinter.printRecord(
                    "employee_id",
                    "employee_name",
                    "payroll_month",
                    "monthly_salary",
                    "working_days",
                    "present_days",
                    "bonus",
                    "net_salary");

            while (true) {
                List<PayrollRecordDownloadRow> rows = recordRepository.findDownloadBatch(
                        jobId,
                        lastId,
                        batchSize);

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
                            row.netSalary());

                    lastId = row.id();
                }
                // Send this batch before reading the next one.
                csvPrinter.flush();
            }
        }
    }

    @Transactional
    public PayrollJobResponse retryJob(UUID jobId) {
        cacheService.evictSummary(jobId);
        // Pessimistic lock prevents concurrent retry race conditions

        PayrollJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new JobNotFoundException("Payroll job not found: " + jobId));
        if (job.getApprovalStatus() == PayrollJob.ApprovalStatus.VOIDED)
            throw new IllegalStateException("Voided job cannot be retried.");

        if (job.getJobStatus() != PayrollJob.JobStatus.FAILED
                && job.getJobStatus() != PayrollJob.JobStatus.PARTIAL) {
            throw new IllegalStateException(
                    "Only FAILED or PARTIAL jobs can be retried. Current status: " + job.getJobStatus());
        }

        Path filePath = Paths.get(job.getFilePath());
        if (!Files.exists(filePath)) {
            throw new IllegalStateException(
                    "Original uploaded CSV file is no longer available on disk for retry. upload again");
        }

        // Flush job state first while managed; bulk JPQL delete clears persistence
        // context afterward.
        job.setJobStatus(PayrollJob.JobStatus.QUEUED);
        job.setProcessedRows(0);
        job.setSuccessCount(0);
        job.setFailedCount(0);
        job.setErrorSummary("Retry queued...");
        job.setStartedAt(null);
        job.setCompletedAt(null);
        PayrollJob savedJob = jobRepository.saveAndFlush(job);

        // Clear previous row errors in one bulk DELETE so retry produces a fresh error
        // report
        errorRepository.deleteByJobId(jobId);

        YearMonth month = YearMonth.parse(savedJob.getPayrollMonth());

        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        try {
                            workerService.processPayrollFile(jobId, filePath, month);
                        } catch (TaskRejectedException rejectedEx) {
                            revertRejectedRetryToFailed(jobId);
                            throw rejectedEx;
                        }
                    }
                });

        return PayrollJobResponse.forUpload(savedJob, false);
    }

    private void revertRejectedRetryToFailed(UUID jobId) {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionTemplate.getTransactionManager());
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        requiresNew.executeWithoutResult(status -> jobRepository.findByIdForUpdate(jobId).ifPresent(j -> {
            j.setJobStatus(PayrollJob.JobStatus.FAILED);
            j.setErrorSummary("Retry rejected because processing queue is full. Safe to retry again.");
            j.setCompletedAt(LocalDateTime.now());
            jobRepository.save(j);
        }));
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
        if (value == null || value.isEmpty())
            return "";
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
        Long lastId = Long.MIN_VALUE;

        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
        try (CSVPrinter csvPrinter = new CSVPrinter(writer, CSVFormat.DEFAULT)) {
            csvPrinter.printRecord("row_number", "employee_id", "error_code", "error_message", "raw_row_data");

            while (true) {
                List<PayrollRowError> errors = errorRepository.findErrorDownloadBatch(jobId, lastId, batchSize);
                if (errors.isEmpty())
                    break;

                for (PayrollRowError err : errors) {
                    csvPrinter.printRecord(
                            err.getRowNumber(),
                            safeCsvCell(err.getEmployeeId()),
                            safeCsvCell(err.getErrorCode()),
                            safeCsvCell(err.getErrorMessage()),
                            safeCsvCell(err.getRawRowData()));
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

        String actor = currentActorEmail();
        if (enforceMakerChecker
                && job.getCreatedBy() != null
                && actor != null
                && job.getCreatedBy().equalsIgnoreCase(actor)) {
            throw new MakerCheckerViolationException(
                    "Maker-checker policy: uploader cannot approve their own payroll job.");
        }

        job.setApprovalStatus(PayrollJob.ApprovalStatus.APPROVED);
        job.setApprovedBy(actor);
        job.setApprovedAt(LocalDateTime.now());
        PayrollJob saved = jobRepository.save(job);
        payrollMetrics.recordJobApproved();
        return PayrollJobResponse.forStatus(saved);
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
        if (job.getJobStatus() == PayrollJob.JobStatus.QUEUED
                || job.getJobStatus() == PayrollJob.JobStatus.PROCESSING) {
            throw new IllegalStateException("Wait for processing to finish before voiding.");
        }

        job.setApprovalStatus(PayrollJob.ApprovalStatus.VOIDED);
        job.setVoidedBy(currentActorEmail());
        job.setVoidedAt(LocalDateTime.now());
        job.setFileHash(job.getFileHash() + "_VOIDED_" + job.getJobId());
        job.setErrorSummary("Payroll job voided. Records cleared for re-upload.");
        PayrollJob savedJob = jobRepository.saveAndFlush(job);

        recordRepository.deleteByJobId(jobId);
        errorRepository.deleteByJobId(jobId);
        payrollMetrics.recordJobVoided();

        return PayrollJobResponse.forStatus(savedJob);
    }

    @Transactional
    public PayrollJobResponse cancelJob(UUID jobId) {
        cacheService.evictSummary(jobId);
        PayrollJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new JobNotFoundException("Payroll job not found: " + jobId));

        if (job.getApprovalStatus() == PayrollJob.ApprovalStatus.VOIDED || job.isCancelRequested()) {
            return PayrollJobResponse.forStatus(job);
        }

        if (job.getJobStatus() != PayrollJob.JobStatus.QUEUED
                && job.getJobStatus() != PayrollJob.JobStatus.PROCESSING) {
            throw new IllegalStateException(
                    "Only queued or in-progress runs can be cancelled. Use Void after completion.");
        }

        workerService.requestCancellation(jobId);
        String actor = currentActorEmail();
        LocalDateTime now = LocalDateTime.now();

        if (job.getJobStatus() == PayrollJob.JobStatus.QUEUED) {
            job.setCancelRequested(true);
            job.setJobStatus(PayrollJob.JobStatus.FAILED);
            job.setApprovalStatus(PayrollJob.ApprovalStatus.VOIDED);
            job.setVoidedBy(actor);
            job.setVoidedAt(now);
            job.setCompletedAt(now);
            job.setSuccessCount(0);
            job.setFailedCount(0);
            String hash = job.getFileHash();
            if (hash != null && !hash.contains("_CANCELLED_") && !hash.contains("_VOIDED_")) {
                job.setFileHash(hash + "_CANCELLED_" + job.getJobId());
            }
            job.setErrorSummary("Cancelled by user before processing started.");
            PayrollJob saved = jobRepository.saveAndFlush(job);
            recordRepository.deleteByJobId(jobId);
            errorRepository.deleteByJobId(jobId);

            PayrollJobResponse response = PayrollJobResponse.forStatus(saved);
            eventPublisher.publishEvent(new PayrollProgressEvent(jobId, response));
            return response;
        }

        // While PROCESSING, avoid modifying the row with @Version-based save() to prevent optimistic lock races with the worker.
        String summary = "Cancellation requested. Stopping batch cleanly...";
        jobRepository.markCancelRequested(jobId, actor, now, summary);

        job.setCancelRequested(true);
        job.setVoidedBy(actor);
        job.setVoidedAt(now);
        job.setErrorSummary(summary);
        return PayrollJobResponse.forStatus(job);
    }

    private String currentActorEmail() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return null;
        }
        return auth.getName();
    }
}
