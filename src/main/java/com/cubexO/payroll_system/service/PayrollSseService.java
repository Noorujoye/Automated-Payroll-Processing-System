package com.cubexO.payroll_system.service;

import com.cubexO.payroll_system.dto.PayrollJobResponse;
import com.cubexO.payroll_system.entity.PayrollJob.JobStatus;
import com.cubexO.payroll_system.event.PayrollProgressEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Service
@Slf4j
@RequiredArgsConstructor
public class PayrollSseService {

    private static final long SSE_TIMEOUT_MS = 30 * 60 * 1000L; // 30 minutes

    private final PayrollService payrollService;
    private final Map<UUID, CopyOnWriteArrayList<SseEmitter>> emittersByJob = new ConcurrentHashMap<>();

    public SseEmitter subscribe(UUID jobId) {
        // Throws 404 JobNotFoundException if jobId is invalid
        PayrollJobResponse current = payrollService.getJobStatus(jobId);

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        List<SseEmitter> jobEmitters = emittersByJob.computeIfAbsent(jobId, id -> new CopyOnWriteArrayList<>());
        jobEmitters.add(emitter);

        emitter.onCompletion(() -> removeEmitter(jobId, emitter));
        emitter.onTimeout(() -> {
            removeEmitter(jobId, emitter);
            emitter.complete();
        });
        emitter.onError(ex -> removeEmitter(jobId, emitter));

        // Push current state immediately on connect
        sendToEmitter(jobId, emitter, current);
        return emitter;
    }

    @EventListener
    public void onProgress(PayrollProgressEvent event) {
        List<SseEmitter> emitters = emittersByJob.get(event.jobId());
        if (emitters == null || emitters.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            sendToEmitter(event.jobId(), emitter, event.snapshot());
        }
    }

    @Scheduled(fixedRate = 15000)
    public void sendKeepAliveHeartbeats() {
        emittersByJob.forEach((jobId, emitters) -> {
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                } catch (IOException | IllegalStateException ex) {
                    removeEmitter(jobId, emitter);
                }
            }
        });
    }

    private void sendToEmitter(UUID jobId, SseEmitter emitter, PayrollJobResponse payload) {
        try {
            emitter.send(SseEmitter.event()
                    .name("progress")
                    .data(payload));

            if (isTerminal(payload.status())) {
                emitter.complete();
                removeEmitter(jobId, emitter);
            }
        } catch (IOException | IllegalStateException ex) {
            removeEmitter(jobId, emitter);
        }
    }

    private void removeEmitter(UUID jobId, SseEmitter emitter) {
        emittersByJob.computeIfPresent(jobId, (id, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
    }

    private boolean isTerminal(JobStatus status) {
        return status == JobStatus.COMPLETED
                || status == JobStatus.PARTIAL
                || status == JobStatus.FAILED;
    }
}