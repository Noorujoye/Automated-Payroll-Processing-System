package com.noorain.payroll.controller.notification;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.noorain.payroll.dto.ApiResponse;
import com.noorain.payroll.entity.PayrollNotification;
import com.noorain.payroll.service.notification.PayrollNotificationService;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/v1/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final PayrollNotificationService notificationService;

    @GetMapping
    public ResponseEntity<ApiResponse<Page<PayrollNotification>>> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity
                .ok(ApiResponse.ok("Notifications fetched.", notificationService.listNotifications(page, size)));
    }

    @GetMapping("/unread-count")
    public ResponseEntity<ApiResponse<Map<String, Long>>> unreadCount() {
        return ResponseEntity
                .ok(ApiResponse.ok("Unread count fetched.", Map.of("unreadCount", notificationService.unreadCount())));
    }

    @PostMapping("/{id}/read")
    public ResponseEntity<ApiResponse<PayrollNotification>> markRead(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok("Notification marked as read.", notificationService.markAsRead(id)));
    }

    @PostMapping("/read-all")
    public ResponseEntity<ApiResponse<Map<String, Integer>>> markAllRead() {
        return ResponseEntity.ok(ApiResponse.ok("All notifications marked as read.",
                Map.of("updated", notificationService.markAllAsRead())));
    }
}