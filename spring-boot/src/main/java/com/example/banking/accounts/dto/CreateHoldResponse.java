package com.example.banking.accounts.dto;

import com.example.banking.accounts.AccountHold;

import java.math.BigDecimal;
import java.util.UUID;

public record CreateHoldResponse(
        UUID holdId,
        UUID accountId,
        BigDecimal amount,
        String status) {

    public static CreateHoldResponse from(AccountHold hold) {
        return new CreateHoldResponse(
                hold.getId(),
                hold.getAccountId(),
                hold.getAmount(),
                hold.getStatus().name());
    }
}
