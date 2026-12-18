package com.example.banking.accounts;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AccountRoutesIntegrationTest {

    private static final Pattern ID_PATTERN = Pattern.compile("\"id\":\"([0-9a-fA-F-]+)\"");
    private static final Pattern HOLD_ID_PATTERN = Pattern.compile("\"hold_id\":\"([0-9a-fA-F-]+)\"");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private UUID customerId;
    private final List<UUID> createdAccountIds = new ArrayList<>();
    private final List<UUID> createdHoldIds = new ArrayList<>();

    @BeforeEach
    void setUpCustomer() {
        customerId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO customers (id, name, status, created_at) VALUES (?, ?, ?, NOW())",
                customerId, "Test Customer", "ACTIVE");
    }

    @AfterEach
    void cleanUp() {
        for (UUID holdId : createdHoldIds) {
            jdbcTemplate.update("DELETE FROM account_holds WHERE id = ?", holdId);
        }
        for (UUID accountId : createdAccountIds) {
            jdbcTemplate.update("DELETE FROM accounts WHERE id = ?", accountId);
        }
        if (customerId != null) {
            jdbcTemplate.update("DELETE FROM customers WHERE id = ?", customerId);
        }
    }

    @Test
    void createGetHoldAndCaptureUpdatesBalancesAndBlocksSecondSettle() throws Exception {
        UUID accountId = createAccount("EUR", "1000.00");

        mockMvc.perform(get("/api/accounts/{id}", accountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance").value(1000.00))
                .andExpect(jsonPath("$.reserved_balance").value(0.00))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        UUID holdId = createHold(accountId, "250.00", "EUR");

        mockMvc.perform(get("/api/accounts/{id}", accountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance").value(750.00))
                .andExpect(jsonPath("$.reserved_balance").value(250.00));

        mockMvc.perform(post("/api/holds/{id}/capture", holdId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hold_id").value(holdId.toString()))
                .andExpect(jsonPath("$.status").value("CAPTURED"));

        mockMvc.perform(get("/api/accounts/{id}", accountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance").value(750.00))
                .andExpect(jsonPath("$.reserved_balance").value(0.00));

        mockMvc.perform(post("/api/holds/{id}/capture", holdId))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_HOLD_STATE"));

        mockMvc.perform(post("/api/holds/{id}/release", holdId))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_HOLD_STATE"));
    }

    @Test
    void holdAndReleaseRestoresAvailableBalance() throws Exception {
        UUID accountId = createAccount("USD", "500.00");
        UUID holdId = createHold(accountId, "200.00", "USD");

        mockMvc.perform(post("/api/holds/{id}/release", holdId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hold_id").value(holdId.toString()))
                .andExpect(jsonPath("$.status").value("RELEASED"));

        mockMvc.perform(get("/api/accounts/{id}", accountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance").value(500.00))
                .andExpect(jsonPath("$.reserved_balance").value(0.00));

        mockMvc.perform(post("/api/holds/{id}/release", holdId))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_HOLD_STATE"));

        mockMvc.perform(post("/api/holds/{id}/capture", holdId))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_HOLD_STATE"));
    }

    @Test
    void createAccountAllowsZeroInitialBalance() throws Exception {
        UUID accountId = createAccount("EUR", "0.00");

        mockMvc.perform(get("/api/accounts/{id}", accountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance").value(0.00))
                .andExpect(jsonPath("$.reserved_balance").value(0.00))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void holdRejectsInsufficientFundsAndCurrencyMismatch() throws Exception {
        UUID accountId = createAccount("EUR", "100.00");

        mockMvc.perform(post("/api/accounts/{id}/holds", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": 150.00,
                                  "currency": "EUR"
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INSUFFICIENT_FUNDS"));

        mockMvc.perform(post("/api/accounts/{id}/holds", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": 50.00,
                                  "currency": "USD"
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("CURRENCY_MISMATCH"));

        mockMvc.perform(get("/api/accounts/{id}", accountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance").value(100.00))
                .andExpect(jsonPath("$.reserved_balance").value(0.00));
    }

    @Test
    void missingResourcesReturn404() throws Exception {
        mockMvc.perform(post("/api/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "customer_id": "%s",
                                  "currency": "EUR",
                                  "initial_balance": 100.00
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("CUSTOMER_NOT_FOUND"));

        mockMvc.perform(get("/api/accounts/{id}", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));

        mockMvc.perform(post("/api/accounts/{id}/holds", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": 50.00,
                                  "currency": "EUR"
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));

        mockMvc.perform(post("/api/holds/{id}/capture", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("HOLD_NOT_FOUND"));

        mockMvc.perform(post("/api/holds/{id}/release", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("HOLD_NOT_FOUND"));
    }

    private UUID createAccount(String currency, String initialBalance) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "customer_id": "%s",
                                  "currency": "%s",
                                  "initial_balance": %s
                                }
                                """.formatted(customerId, currency, initialBalance)))
                .andExpect(status().isCreated())
                .andReturn();

        UUID id = extractUuid(ID_PATTERN, result.getResponse().getContentAsString());
        createdAccountIds.add(id);
        return id;
    }

    private UUID createHold(UUID accountId, String amount, String currency) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/accounts/{id}/holds", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "payment_id": "%s",
                                  "amount": %s,
                                  "currency": "%s"
                                }
                                """.formatted(UUID.randomUUID(), amount, currency)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn();

        UUID holdId = extractUuid(HOLD_ID_PATTERN, result.getResponse().getContentAsString());
        createdHoldIds.add(holdId);
        return holdId;
    }

    private static UUID extractUuid(Pattern pattern, String json) {
        Matcher matcher = pattern.matcher(json);
        if (!matcher.find()) {
            throw new IllegalStateException("Could not find UUID matching " + pattern + " in: " + json);
        }
        return UUID.fromString(matcher.group(1));
    }
}
