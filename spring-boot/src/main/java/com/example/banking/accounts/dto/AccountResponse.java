package com.example.banking.accounts.dto;

import com.example.banking.accounts.Account;

import java.math.BigDecimal;
import java.util.UUID;

public record AccountResponse(
        UUID id,
        UUID customerId,
        String currency,
        BigDecimal availableBalance,
        BigDecimal reservedBalance,
        String status) {

    public static AccountResponse from(Account account) {
        return new AccountResponse(
                account.getId(),
                account.getCustomerId(),
                account.getCurrency(),
                account.getAvailableBalance(),
                account.getReservedBalance(),
                "ACTIVE");
    }
}
