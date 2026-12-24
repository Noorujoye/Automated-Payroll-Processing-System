package com.noorain.payroll.controller.payroll;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import com.noorain.payroll.dto.ApiResponse;
import com.noorain.payroll.dto.payroll.PayrollJobResponse;
import com.noorain.payroll.dto.payroll.PayrollJobResultsResponse;
import com.noorain.payroll.dto.payroll.PayrollJobSummaryResponse;
import com.noorain.payroll.entity.PayrollJob;
import com.noorain.payroll.exception.DownloadNotReadyException;
import com.noorain.payroll.service.payroll.PayrollService;
import com.noorain.payroll.service.payroll.PayrollSseService;

import java.time.YearMonth;
import java.util.UUID;

@RestController
@RequestMapping("/v1/payroll")
@RequiredArgsConstructor
public class PayrollController {

    private final PayrollService payrollService;
    private final PayrollSseService payrollSseService;

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<PayrollJobResponse>> uploadPayrollCSV(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "payroll_month", required = false) YearMonth payrollMonth) {

        PayrollJobResponse response = payrollService.initiatePayrollUpload(file, payrollMonth);

        boolean alreadyFinished = response.duplicate() &&
                (response.status() == PayrollJob.JobStatus.COMPLETED
                        || response.status() == PayrollJob.JobStatus.PARTIAL
                        || response.status() == PayrollJob.JobStatus.FAILED);

        if (alreadyFinished) {
            return ResponseEntity.ok(
                    ApiResponse.ok("Duplicate file upload; returning existing payroll job.", response));
        }

        String msg = response.duplicate()
                ? "Duplicate file upload; payroll job is already in progress."
                : "Payroll upload accepted and queued for processing.";
        return ResponseEntity.accepted()
                .body(ApiResponse.ok(msg, response));
    }

    @GetMapping("/jobs/{jobId}")
    public ResponseEntity<ApiResponse<PayrollJobResponse>> jobStatus(
            @PathVariable("jobId") UUID jobId) {
        PayrollJobResponse status = payrollService.getJobStatus(jobId);
        return ResponseEntity.ok(ApiResponse.ok("Job status fetched successfully.", status));
    }

    @GetMapping("/jobs/{jobId}/download")
    public ResponseEntity<StreamingResponseBody> download(@PathVariable("jobId") UUID jobId) {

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
                                .toString())
                .body(body);
    }

    @PostMapping("/jobs/{jobId}/retry")
    public ResponseEntity<ApiResponse<PayrollJobResponse>> retry(@PathVariable("jobId") UUID jobId) {
        PayrollJobResponse response = payrollService.retryJob(jobId);
        return ResponseEntity.accepted()
                .body(ApiResponse.ok("Payroll job retry queued successfully.", response));
    }

    @GetMapping("/jobs/{jobId}/summary")
    public ResponseEntity<ApiResponse<PayrollJobSummaryResponse>> jobSummary(
            @PathVariable("jobId") UUID jobId) {
        PayrollJobSummaryResponse summary = payrollService.getJobSummary(jobId);
        return ResponseEntity.ok(ApiResponse.ok("Payroll summary fetched successfully.", summary));
    }

    @GetMapping("/jobs")
    public ResponseEntity<ApiResponse<Page<PayrollJobResponse>>> listJobs(
            @RequestParam(value = "payroll_month", required = false) YearMonth payrollMonth,
            @RequestParam(value = "status", required = false) PayrollJob.JobStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Page<PayrollJobResponse> jobs = payrollService.listJobs(payrollMonth, status, page, size);
        return ResponseEntity.ok(ApiResponse.ok("Payroll jobs fetched successfully.", jobs));
    }

    @GetMapping("/jobs/{jobId}/results")
    public ResponseEntity<ApiResponse<PayrollJobResultsResponse>> jobResult(
            @PathVariable UUID jobId,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        PayrollJobResultsResponse results = payrollService.getJobResults(jobId, search, page, size);
        return ResponseEntity.ok(ApiResponse.ok("Job results fetched successfully.", results));
    }

    @GetMapping("/jobs/{jobId}/errors/download")
    public ResponseEntity<StreamingResponseBody> downloadErrors(@PathVariable("jobId") UUID jobId) {
        PayrollJobResponse status = payrollService.getJobStatus(jobId);
        if (status.status() == PayrollJob.JobStatus.QUEUED || status.status() == PayrollJob.JobStatus.PROCESSING) {
            throw new DownloadNotReadyException("Error report is not ready while job is still processing.");
        }
        if (status.failedCount() == null || status.failedCount() == 0) {
            throw new IllegalStateException("This job has no row errors to download.");
        }

        StreamingResponseBody body = output -> payrollService.writeErrorResultsCsv(jobId, output);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename("payroll-errors-" + jobId + ".csv")
                                .build()
                                .toString())
                .body(body);
    }

    @GetMapping(value = "/jobs/{jobId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamJobProgress(@PathVariable("jobId") UUID jobId) {
        return payrollSseService.subscribe(jobId);
    }

    @PostMapping("/jobs/{jobId}/approve")
    public ResponseEntity<ApiResponse<PayrollJobResponse>> approve(@PathVariable("jobId") UUID jobId) {
        return ResponseEntity.ok(ApiResponse.ok("Payroll job approved.", payrollService.approveJob(jobId)));
    }

    @PostMapping("/jobs/{jobId}/void")
    public ResponseEntity<ApiResponse<PayrollJobResponse>> voidJob(@PathVariable("jobId") UUID jobId) {
        return ResponseEntity
                .ok(ApiResponse.ok("Payroll job voided and records cleared.", payrollService.voidJob(jobId)));
    }

    @PostMapping("/jobs/{jobId}/cancel")
    public ResponseEntity<ApiResponse<PayrollJobResponse>> cancelJob(@PathVariable("jobId") UUID jobId) {
        PayrollJobResponse response = payrollService.cancelJob(jobId);
        String msg = (response.status() == PayrollJob.JobStatus.FAILED
                && response.approvalStatus() == PayrollJob.ApprovalStatus.VOIDED)
                        ? "Payroll run cancelled."
                        : "Cancellation requested; stopping processing cleanly.";
        return ResponseEntity.ok(ApiResponse.ok(msg, response));
    }
}
