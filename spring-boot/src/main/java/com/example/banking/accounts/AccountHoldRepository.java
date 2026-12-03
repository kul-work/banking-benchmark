package com.example.banking.accounts;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.Optional;
import java.util.UUID;

public interface AccountHoldRepository extends JpaRepository<AccountHold, UUID> {

    // Capture and release must settle a hold exactly once; the pessimistic
    // write lock serializes concurrent transitions on the same hold row.
    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<AccountHold> findById(UUID id);
}
