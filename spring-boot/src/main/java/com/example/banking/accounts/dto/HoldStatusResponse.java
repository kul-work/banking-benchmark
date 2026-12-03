package com.example.banking.accounts.dto;

import java.util.UUID;

public record HoldStatusResponse(UUID holdId, String status) {
}
