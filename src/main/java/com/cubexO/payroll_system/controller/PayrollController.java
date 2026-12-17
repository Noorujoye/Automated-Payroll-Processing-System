package com.cubexO.payroll_system.controller;

import com.cubexO.payroll_system.dto.ApiResponse;
import com.cubexO.payroll_system.dto.PayrollJobResponse;
import com.cubexO.payroll_system.dto.PayrollJobResultsResponse;
import com.cubexO.payroll_system.entity.PayrollJob;
import com.cubexO.payroll_system.exception.DownloadNotReadyException;
import com.cubexO.payroll_system.service.PayrollService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.time.YearMonth;
import java.util.UUID;

@RestController
@RequestMapping("/v1/payroll")
@RequiredArgsConstructor
public class PayrollController {

    private final PayrollService payrollService;

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<PayrollJobResponse>> uploadPayrollCSV(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "payroll_month", required = false) YearMonth payrollMonth ) {

        PayrollJobResponse response = payrollService.initiatePayrollUpload(file, payrollMonth);

        boolean alreadyFinished = response.duplicate() &&
                (response.status() == PayrollJob.JobStatus.COMPLETED
                        || response.status() == PayrollJob.JobStatus.PARTIAL
                        || response.status() == PayrollJob.JobStatus.FAILED);

        if (alreadyFinished) {
            return ResponseEntity.ok(
                    ApiResponse.ok("Duplicate file upload; returning existing payroll job.", response)
            );
        }

        String msg = response.duplicate()
                ? "Duplicate file upload; payroll job is already in progress."
                : "Payroll upload accepted and queued for processing.";
        return ResponseEntity.accepted()
                .body(ApiResponse.ok(msg, response));
    }

    @GetMapping("/jobs/{job_id}")
    public ResponseEntity<ApiResponse<PayrollJobResponse>> jobStatus(
            @PathVariable("job_id") UUID jobId) {
        PayrollJobResponse status = payrollService.getJobStatus(jobId);
        return ResponseEntity.ok(ApiResponse.ok("Job status fetched successfully.", status));
    }

    @GetMapping("/jobs/{job_id}/results")
    public ResponseEntity<ApiResponse<PayrollJobResultsResponse>> job_result(
            @PathVariable UUID job_id,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        PayrollJobResultsResponse results = payrollService.getJobResults(job_id, page, size);
        return ResponseEntity.ok(ApiResponse.ok("Job results fetched successfully.", results));
    }

    @GetMapping("/jobs/{job_id}/download")
    public ResponseEntity<StreamingResponseBody> download(@PathVariable("job_id") UUID jobId) {

        PayrollJobResponse status = payrollService.getJobStatus(jobId);

        if (!Boolean.TRUE.equals(status.downloadReady())) {
            throw new DownloadNotReadyException("Payroll results are not ready to download.");
        }

        StreamingResponseBody body = output -> payrollService.writeSuccessfulResultsCsv(jobId, output);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename("payroll-" + jobId + ".csv")
                                .build()
                                .toString()
                )
                .body(body);
    }
}
