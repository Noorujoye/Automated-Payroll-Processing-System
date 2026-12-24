package com.noorain.payroll.service.notification;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.noorain.payroll.entity.PayrollNotification;
import com.noorain.payroll.entity.PayrollNotification.NotificationType;
import com.noorain.payroll.event.PayrollJobCompletedEvent;
import com.noorain.payroll.exception.ResourceNotFoundException;
import com.noorain.payroll.repository.PayrollNotificationRepository;

import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class PayrollNotificationService {

    private final PayrollNotificationRepository notificationRepo;

    @Async("notificationTaskExecutor")
    @EventListener
    public void onJobCompleted(PayrollJobCompletedEvent event) {
        NotificationType type = switch (event.status()) {
            case COMPLETED -> NotificationType.SUCCESS;
            case PARTIAL -> NotificationType.WARNING;
            default -> NotificationType.ERROR;
        };

        String title = String.format("Payroll %s — %s", event.payrollMonth(), event.status());
        String msg = String.format("Job %s finished: %d succeeded, %d failed out of %d rows.",
                event.jobId().toString().substring(0, 8),
                event.successCount(), event.failedCount(), event.totalRows());

        notificationRepo.save(PayrollNotification.builder()
                .jobId(event.jobId())
                .title(title)
                .message(msg)
                .type(type)
                .build());

        log.info("In-app notification created: {} | {}", title, msg);
    }

    @Transactional(readOnly = true)
    public Page<PayrollNotification> listNotifications(int page, int size) {
        return notificationRepo.findAllByOrderByCreatedAtDesc(
                PageRequest.of(Math.max(0, page), Math.min(Math.max(1, size), 50)));
    }

    @Transactional(readOnly = true)
    public long unreadCount() {
        return notificationRepo.countByIsReadFalse();
    }

    @Transactional
    public PayrollNotification markAsRead(UUID notificationId) {
        PayrollNotification n = notificationRepo.findById(notificationId)
                .orElseThrow(() -> new ResourceNotFoundException("Notification not found: " + notificationId));
        n.setRead(true);
        return notificationRepo.save(n);
    }

    @Transactional
    public int markAllAsRead() {
        return notificationRepo.markAllAsRead();
    }
}