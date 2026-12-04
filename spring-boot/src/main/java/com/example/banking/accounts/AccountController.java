package com.example.banking.accounts;

import com.example.banking.accounts.dto.AccountResponse;
import com.example.banking.accounts.dto.CreateAccountRequest;
import com.example.banking.accounts.dto.CreateHoldRequest;
import com.example.banking.accounts.dto.CreateHoldResponse;
import com.example.banking.accounts.dto.HoldStatusResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api")
public class AccountController {

    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping("/accounts")
    public ResponseEntity<AccountResponse> createAccount(@Valid @RequestBody CreateAccountRequest request) {
        Account account = accounts.create(request.customerId(), request.currency(), request.initialBalance());
        return ResponseEntity.status(HttpStatus.CREATED).body(AccountResponse.from(account));
    }

    @GetMapping("/accounts/{accountId}")
    public AccountResponse getAccount(@PathVariable UUID accountId) {
        return AccountResponse.from(accounts.get(accountId));
    }

    @PostMapping("/accounts/{accountId}/holds")
    public ResponseEntity<CreateHoldResponse> createHold(
            @PathVariable UUID accountId,
            @Valid @RequestBody CreateHoldRequest request) {
        AccountHold hold = accounts.createHold(
                accountId, request.paymentId(), request.amount(), request.currency());
        return ResponseEntity.status(HttpStatus.CREATED).body(CreateHoldResponse.from(hold));
    }

    @PostMapping("/holds/{holdId}/capture")
    public HoldStatusResponse captureHold(@PathVariable UUID holdId) {
        return fromHold(accounts.captureHold(holdId));
    }

    @PostMapping("/holds/{holdId}/release")
    public HoldStatusResponse releaseHold(@PathVariable UUID holdId) {
        return fromHold(accounts.releaseHold(holdId));
    }

    private HoldStatusResponse fromHold(AccountHold hold) {
        return new HoldStatusResponse(hold.getId(), hold.getStatus().name());
    }
}
