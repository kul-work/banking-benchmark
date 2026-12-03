package com.example.banking.accounts;

import com.example.banking.api.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

import static com.example.banking.api.ErrorCode.ACCOUNT_NOT_FOUND;
import static com.example.banking.api.ErrorCode.CURRENCY_MISMATCH;
import static com.example.banking.api.ErrorCode.CUSTOMER_NOT_FOUND;
import static com.example.banking.api.ErrorCode.HOLD_NOT_FOUND;
import static com.example.banking.api.ErrorCode.INSUFFICIENT_FUNDS;
import static com.example.banking.api.ErrorCode.INVALID_HOLD_STATE;

@Service
public class AccountService {

    private final AccountRepository accounts;
    private final AccountHoldRepository holds;
    private final CustomerRepository customers;

    public AccountService(AccountRepository accounts, AccountHoldRepository holds, CustomerRepository customers) {
        this.accounts = accounts;
        this.holds = holds;
        this.customers = customers;
    }

    @Transactional(readOnly = true)
    public Account get(UUID accountId) {
        return accounts.findById(accountId)
                .orElseThrow(() -> new ApiException(ACCOUNT_NOT_FOUND, "Account " + accountId + " was not found"));
    }

    @Transactional
    public Account create(UUID customerId, String currency, BigDecimal initialBalance) {
        if (!customers.existsById(customerId)) {
            throw new ApiException(CUSTOMER_NOT_FOUND, "Customer " + customerId + " was not found");
        }
        return accounts.save(new Account(UUID.randomUUID(), customerId, currency, initialBalance));
    }

    @Transactional
    public AccountHold createHold(UUID accountId, UUID paymentId, BigDecimal amount, String currency) {
        Account account = get(accountId);
        if (!account.getCurrency().equals(currency)) {
            throw new ApiException(CURRENCY_MISMATCH,
                    "Hold currency " + currency + " does not match account currency " + account.getCurrency());
        }
        if (account.getAvailableBalance().compareTo(amount) < 0) {
            throw new ApiException(INSUFFICIENT_FUNDS, "Available balance is insufficient for the requested hold");
        }
        account.setAvailableBalance(account.getAvailableBalance().subtract(amount));
        account.setReservedBalance(account.getReservedBalance().add(amount));
        return holds.save(new AccountHold(UUID.randomUUID(), accountId, paymentId, amount));
    }

    @Transactional
    public AccountHold captureHold(UUID holdId) {
        return settleHold(holdId, HoldStatus.CAPTURED);
    }

    @Transactional
    public AccountHold releaseHold(UUID holdId) {
        return settleHold(holdId, HoldStatus.RELEASED);
    }

    // A hold must be settled exactly once: the pessimistic lock on the hold row
    // (see AccountHoldRepository) serializes concurrent capture/release attempts,
    // and the account update is guarded by the @Version optimistic lock.
    private AccountHold settleHold(UUID holdId, HoldStatus target) {
        AccountHold hold = holds.findById(holdId)
                .orElseThrow(() -> new ApiException(HOLD_NOT_FOUND, "Hold " + holdId + " was not found"));
        if (hold.getStatus() != HoldStatus.ACTIVE) {
            throw new ApiException(INVALID_HOLD_STATE,
                    "Hold cannot be " + target.name().toLowerCase() + " in its current state " + hold.getStatus());
        }
        Account account = get(hold.getAccountId());
        account.setReservedBalance(account.getReservedBalance().subtract(hold.getAmount()));
        if (target == HoldStatus.RELEASED) {
            account.setAvailableBalance(account.getAvailableBalance().add(hold.getAmount()));
        }
        hold.setStatus(target);
        return hold;
    }
}
