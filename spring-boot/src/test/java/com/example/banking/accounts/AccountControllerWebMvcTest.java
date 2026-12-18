package com.example.banking.accounts;

import com.example.banking.api.ApiException;
import com.example.banking.api.ErrorCode;
import com.example.banking.api.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AccountController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandler.class)
class AccountControllerWebMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AccountService accountService;

    @Test
    void createAccountReturns201WithSnakeCasePayload() throws Exception {
        UUID customerId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        Account account = new Account(accountId, customerId, "EUR", new BigDecimal("1000.00"));

        when(accountService.create(eq(customerId), eq("EUR"), eq(new BigDecimal("1000.00"))))
                .thenReturn(account);

        mockMvc.perform(post("/api/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "customer_id": "%s",
                                  "currency": "EUR",
                                  "initial_balance": 1000.00
                                }
                                """.formatted(customerId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(accountId.toString()))
                .andExpect(jsonPath("$.customer_id").value(customerId.toString()))
                .andExpect(jsonPath("$.currency").value("EUR"))
                .andExpect(jsonPath("$.available_balance").value(1000.00))
                .andExpect(jsonPath("$.reserved_balance").value(0))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void createAccountRejectsInvalidCurrencyAndNegativeBalanceWith422() throws Exception {
        UUID customerId = UUID.randomUUID();

        mockMvc.perform(post("/api/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "customer_id": "%s",
                                  "currency": "eur",
                                  "initial_balance": 100.00
                                }
                                """.formatted(customerId)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").isNotEmpty());

        mockMvc.perform(post("/api/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "customer_id": "%s",
                                  "currency": "EUR",
                                  "initial_balance": -1.00
                                }
                                """.formatted(customerId)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        verifyNoInteractions(accountService);
    }

    @Test
    void createAccountAcceptsZeroInitialBalanceAndRejectsMissingFieldsOrMalformedJson() throws Exception {
        UUID customerId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        when(accountService.create(eq(customerId), eq("EUR"), eq(new BigDecimal("0.00"))))
                .thenReturn(new Account(accountId, customerId, "EUR", new BigDecimal("0.00")));

        mockMvc.perform(post("/api/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "customer_id": "%s",
                                  "currency": "EUR",
                                  "initial_balance": 0.00
                                }
                                """.formatted(customerId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.available_balance").value(0.00));

        mockMvc.perform(post("/api/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
    }

    @Test
    void createAccountReturns404WhenCustomerMissing() throws Exception {
        UUID customerId = UUID.randomUUID();
        when(accountService.create(any(), any(), any()))
                .thenThrow(new ApiException(ErrorCode.CUSTOMER_NOT_FOUND, "Customer not found"));

        mockMvc.perform(post("/api/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "customer_id": "%s",
                                  "currency": "EUR",
                                  "initial_balance": 0.00
                                }
                                """.formatted(customerId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("CUSTOMER_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Customer not found"));
    }

    @Test
    void createAccountReturns409OnOptimisticLockConflict() throws Exception {
        UUID customerId = UUID.randomUUID();
        when(accountService.create(any(), any(), any()))
                .thenThrow(new ObjectOptimisticLockingFailureException(Account.class, customerId));

        mockMvc.perform(post("/api/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "customer_id": "%s",
                                  "currency": "EUR",
                                  "initial_balance": 100.00
                                }
                                """.formatted(customerId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONCURRENT_UPDATE"));
    }

    @Test
    void getAccountReturns200And400OnInvalidUuidPathAnd404WhenMissing() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        when(accountService.get(accountId))
                .thenReturn(new Account(accountId, customerId, "EUR", new BigDecimal("500.00")));

        mockMvc.perform(get("/api/accounts/{id}", accountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(accountId.toString()))
                .andExpect(jsonPath("$.available_balance").value(500.00))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(get("/api/accounts/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));

        UUID missingId = UUID.randomUUID();
        when(accountService.get(missingId))
                .thenThrow(new ApiException(ErrorCode.ACCOUNT_NOT_FOUND, "Account not found"));

        mockMvc.perform(get("/api/accounts/{id}", missingId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void createHoldReturns201And404WhenAccountMissing() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        UUID holdId = UUID.randomUUID();
        AccountHold hold = new AccountHold(holdId, accountId, paymentId, new BigDecimal("200.00"));

        when(accountService.createHold(eq(accountId), eq(paymentId), eq(new BigDecimal("200.00")), eq("EUR")))
                .thenReturn(hold);

        mockMvc.perform(post("/api/accounts/{id}/holds", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": 200.00,
                                  "currency": "EUR"
                                }
                                """.formatted(paymentId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.hold_id").value(holdId.toString()))
                .andExpect(jsonPath("$.account_id").value(accountId.toString()))
                .andExpect(jsonPath("$.amount").value(200.00))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        UUID missingAccountId = UUID.randomUUID();
        when(accountService.createHold(eq(missingAccountId), any(), any(), any()))
                .thenThrow(new ApiException(ErrorCode.ACCOUNT_NOT_FOUND, "Account not found"));

        mockMvc.perform(post("/api/accounts/{id}/holds", missingAccountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": 50.00,
                                  "currency": "EUR"
                                }
                                """.formatted(paymentId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void createHoldRejectsNonPositiveAmountWith422() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        mockMvc.perform(post("/api/accounts/{id}/holds", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": 0.00,
                                  "currency": "EUR"
                                }
                                """.formatted(paymentId)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        verifyNoInteractions(accountService);
    }

    @Test
    void createHoldRejectsNegativeAmountInvalidCurrencyMissingFieldsAndBadPathOrJson() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        mockMvc.perform(post("/api/accounts/{id}/holds", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": -10.00,
                                  "currency": "EUR"
                                }
                                """.formatted(paymentId)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/accounts/{id}/holds", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": 10.00,
                                  "currency": "eu"
                                }
                                """.formatted(paymentId)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/accounts/{id}/holds", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/accounts/not-a-uuid/holds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": 10.00,
                                  "currency": "EUR"
                                }
                                """.formatted(paymentId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));

        mockMvc.perform(post("/api/accounts/{id}/holds", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));

        verifyNoInteractions(accountService);
    }

    @Test
    void captureAndReleaseReturn400OnInvalidUuidPath() throws Exception {
        mockMvc.perform(post("/api/holds/not-a-uuid/capture"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));

        mockMvc.perform(post("/api/holds/not-a-uuid/release"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));

        verifyNoInteractions(accountService);
    }

    @Test
    void createHoldMapsOptimisticLockConflictTo409() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        when(accountService.createHold(eq(accountId), eq(paymentId), eq(new BigDecimal("50.00")), eq("EUR")))
                .thenThrow(new ObjectOptimisticLockingFailureException(Account.class, accountId));

        mockMvc.perform(post("/api/accounts/{id}/holds", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": 50.00,
                                  "currency": "EUR"
                                }
                                """.formatted(paymentId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONCURRENT_UPDATE"));
    }

    @Test
    void captureAndReleaseReturn200AndMap404And409And422() throws Exception {
        UUID holdId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        AccountHold captured = new AccountHold(holdId, accountId, paymentId, new BigDecimal("200.00"));
        captured.setStatus(HoldStatus.CAPTURED);
        when(accountService.captureHold(holdId)).thenReturn(captured);

        mockMvc.perform(post("/api/holds/{id}/capture", holdId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hold_id").value(holdId.toString()))
                .andExpect(jsonPath("$.status").value("CAPTURED"));

        AccountHold released = new AccountHold(holdId, accountId, paymentId, new BigDecimal("200.00"));
        released.setStatus(HoldStatus.RELEASED);
        when(accountService.releaseHold(holdId)).thenReturn(released);

        mockMvc.perform(post("/api/holds/{id}/release", holdId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hold_id").value(holdId.toString()))
                .andExpect(jsonPath("$.status").value("RELEASED"));

        UUID missingHoldId = UUID.randomUUID();
        when(accountService.captureHold(missingHoldId))
                .thenThrow(new ApiException(ErrorCode.HOLD_NOT_FOUND, "Hold not found"));
        when(accountService.releaseHold(missingHoldId))
                .thenThrow(new ApiException(ErrorCode.HOLD_NOT_FOUND, "Hold not found"));

        mockMvc.perform(post("/api/holds/{id}/capture", missingHoldId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("HOLD_NOT_FOUND"));
        mockMvc.perform(post("/api/holds/{id}/release", missingHoldId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("HOLD_NOT_FOUND"));

        UUID conflictHoldId = UUID.randomUUID();
        when(accountService.captureHold(conflictHoldId))
                .thenThrow(new ObjectOptimisticLockingFailureException(Account.class, accountId));
        when(accountService.releaseHold(conflictHoldId))
                .thenThrow(new ObjectOptimisticLockingFailureException(Account.class, accountId));

        mockMvc.perform(post("/api/holds/{id}/capture", conflictHoldId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONCURRENT_UPDATE"));
        mockMvc.perform(post("/api/holds/{id}/release", conflictHoldId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONCURRENT_UPDATE"));

        UUID invalidStateHoldId = UUID.randomUUID();
        when(accountService.captureHold(invalidStateHoldId))
                .thenThrow(new ApiException(ErrorCode.INVALID_HOLD_STATE, "Already released"));
        when(accountService.releaseHold(invalidStateHoldId))
                .thenThrow(new ApiException(ErrorCode.INVALID_HOLD_STATE, "Already captured"));

        mockMvc.perform(post("/api/holds/{id}/capture", invalidStateHoldId))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_HOLD_STATE"));
        mockMvc.perform(post("/api/holds/{id}/release", invalidStateHoldId))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_HOLD_STATE"));
    }
}
