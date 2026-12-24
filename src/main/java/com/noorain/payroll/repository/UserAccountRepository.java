package com.noorain.payroll.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.noorain.payroll.entity.UserAccount;

import java.util.Optional;
import java.util.UUID;

public interface UserAccountRepository extends JpaRepository<UserAccount, UUID> {
    Optional<UserAccount> findByEmailIgnoreCase(String email);

    boolean existsByEmailIgnoreCase(String email);

    boolean existsByRole(UserAccount.Role role);
}
