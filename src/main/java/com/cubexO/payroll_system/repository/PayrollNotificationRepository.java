package com.cubexO.payroll_system.repository;

import com.cubexO.payroll_system.entity.PayrollNotification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.UUID;

public interface PayrollNotificationRepository extends JpaRepository<PayrollNotification, UUID> {
    Page<PayrollNotification> findAllByOrderByCreatedAtDesc(Pageable pageable);
    long countByIsReadFalse();

    @Modifying
    @Query("UPDATE PayrollNotification n SET n.isRead = true WHERE n.isRead = false")
    int markAllAsRead();
}
