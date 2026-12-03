package com.example.banking.accounts.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.util.UUID;

public record CreateAccountRequest(
        @NotNull UUID customerId,
        @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
        @NotNull @PositiveOrZero BigDecimal initialBalance) {
}
