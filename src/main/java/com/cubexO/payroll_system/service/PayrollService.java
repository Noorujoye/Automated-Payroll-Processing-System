package com.cubexO.payroll_system.service;

import com.cubexO.payroll_system.dto.PayrollJobResponse;
import com.cubexO.payroll_system.dto.PayrollJobResultsResponse;
import com.cubexO.payroll_system.dto.PayrollRecordDownloadRow;
import com.cubexO.payroll_system.entity.PayrollJob;
import com.cubexO.payroll_system.entity.PayrollRecord;
import com.cubexO.payroll_system.entity.PayrollRowError;
import com.cubexO.payroll_system.exception.JobNotFoundException;
import com.cubexO.payroll_system.exception.WrongFileTypeException;
import com.cubexO.payroll_system.repository.PayrollJobRepository;
import com.cubexO.payroll_system.repository.PayrollRecordRepository;
import com.cubexO.payroll_system.repository.PayrollRowErrorRepository;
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
import java.security.NoSuchAlgorithmException;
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

        //validating fileType and expected columns
        YearMonth effectiveMonth = validateCSV(file, payrollMonth);

        Path tempOrSavedPath = null;
        try {
            //File is new , save file for further processing
            Files.createDirectories(UPLOAD_DIR);
            UUID jobId = UUID.randomUUID();
            Path normalizedBaseDir = UPLOAD_DIR.toAbsolutePath().normalize();
            tempOrSavedPath = normalizedBaseDir.resolve(
                    jobId + "_" + effectiveMonth + ".csv"
            );
            //save file to disk and computing SHA-256 hash for unique entry
            String fileHash = saveAndComputeFileHash(file, tempOrSavedPath, effectiveMonth);

            // Idempotency:
            //Check DB — if duplicate, exit before writing anything to disk!
            Optional<PayrollJob> existingJob = jobRepository.findByFileHash(fileHash);

            if (existingJob.isPresent() && existingJob.get().getJobStatus() != PayrollJob.JobStatus.FAILED) {
                Files.deleteIfExists(tempOrSavedPath); //delete current file saved, if already job is present in db
                return PayrollJobResponse.forUpload(existingJob.get(), true);
            }

            // if previous file upload is failed then archives its hash so that retry can work
            if (existingJob.isPresent()) {
                PayrollJob failedJob = existingJob.get();
                failedJob.setFileHash(fileHash + "_FAILED_" + failedJob.getJobId());
                jobRepository.saveAndFlush(failedJob);
            }

            PayrollJob job = PayrollJob.builder()
                    .jobId(jobId)
                    .payrollMonth(effectiveMonth.toString())
                    .totalRows(0)
                    .fileHash(fileHash)
                    .filePath(tempOrSavedPath.toString())
                    .jobStatus(PayrollJob.JobStatus.QUEUED)
                    .build();

            //saving job, if there are changes in two table then I may use transaction
            // commits immediately before async worker starts
            jobRepository.save(job);

            //Trigger async background worker after job saved to db
            workerService.processPayrollFile(jobId, tempOrSavedPath, effectiveMonth);
            return PayrollJobResponse.forUpload(job , false);
        } catch (DataIntegrityViolationException raceException) {
            deleteQuietly(tempOrSavedPath);
            // Recompute hash or query if concurrent request just inserted it
            String hash = computeHashQuietly(file, effectiveMonth);
            PayrollJob winningJob = jobRepository.findByFileHash(hash)
                    .orElseThrow(() -> raceException);
            return PayrollJobResponse.forUpload(winningJob, true);
        } catch (IOException e) {
            deleteQuietly(tempOrSavedPath);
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

    /*
    private String saveFileAndComputeHash(MultipartFile file, Path saveFilePath, YearMonth payrollMonth) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");

            try (InputStream inputStream = file.getInputStream();
                 DigestInputStream digestStream = new DigestInputStream(inputStream, digest)) {
                 Files.copy(digestStream, saveFilePath, StandardCopyOption.REPLACE_EXISTING);
            }
            digest.update(payrollMonth.toString().getBytes(StandardCharsets.UTF_8));

            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalArgumentException("SHA-256 algorithm is not available!", e);
        }
    }

     */


    private String saveAndComputeFileHash(MultipartFile file, Path targetPath, YearMonth payrollMonth) throws IOException {
        try {
            MessageDigest digestInstance = MessageDigest.getInstance("SHA-256");
            try (InputStream inputStream = file.getInputStream()) {
                DigestInputStream dig = new  DigestInputStream(inputStream, digestInstance);
                Files.copy(dig, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
            String monthKey = (payrollMonth != null) ?  payrollMonth.toString() : "CSV_EMBEDDED";
            // same file for different or next month can be uploaded
            digestInstance.update(monthKey.toString().getBytes(StandardCharsets.UTF_8));
            // converts the byte arr into 64 char hex string
            return HexFormat.of().formatHex(digestInstance.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm is not available!", e);
        }
    }

    private String computeHashQuietly(MultipartFile file, YearMonth payrollMonth) {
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

        Pageable batchSize = PageRequest.of(0, DOWNLOAD_BATCH_SIZE);
        Long lastId = 0L;

        BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(output, StandardCharsets.UTF_8)
        );

        try (CSVPrinter csvPrinter =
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
    }
}
