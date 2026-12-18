package com.example.banking.accounts;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AccountConcurrencyIntegrationTest {

    private static final Pattern ID_PATTERN = Pattern.compile("\"id\":\"([0-9a-fA-F-]+)\"");
    private static final Pattern HOLD_ID_PATTERN = Pattern.compile("\"hold_id\":\"([0-9a-fA-F-]+)\"");

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AccountRepository accountRepository;

    private final HttpClient http = HttpClient.newHttpClient();
    private UUID customerId;
    private UUID accountId;

    @BeforeEach
    void setUp() throws Exception {
        customerId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO customers (id, name, status, created_at) VALUES (?, ?, ?, NOW())",
                customerId, "Concurrency Customer", "ACTIVE");

        HttpResponse<String> response = postJson("/api/accounts", """
                {
                  "customer_id": "%s",
                  "currency": "EUR",
                  "initial_balance": 1000.00
                }
                """.formatted(customerId));
        assertThat(response.statusCode()).isEqualTo(201);
        accountId = extractUuid(ID_PATTERN, response.body());
    }

    @AfterEach
    void cleanUp() {
        if (accountId != null) {
            jdbcTemplate.update("DELETE FROM account_holds WHERE account_id = ?", accountId);
            jdbcTemplate.update("DELETE FROM accounts WHERE id = ?", accountId);
        }
        if (customerId != null) {
            jdbcTemplate.update("DELETE FROM customers WHERE id = ?", customerId);
        }
    }

    @Test
    void concurrentHoldsPreserveBalanceInvariantAndSurfaceConflicts() throws Exception {
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Integer>> tasks = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            tasks.add(() -> {
                ready.countDown();
                start.await();
                HttpResponse<String> resp = postJson("/api/accounts/" + accountId + "/holds", """
                        {
                          "payment_id": "%s",
                          "amount": 100.00,
                          "currency": "EUR"
                        }
                        """.formatted(UUID.randomUUID()));
                return resp.statusCode();
            });
        }

        List<Integer> statuses;
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (Callable<Integer> task : tasks) {
                futures.add(pool.submit(task));
            }
            ready.await();
            start.countDown();

            statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
        }

        long created = statuses.stream().filter(s -> s == 201).count();
        long conflicts = statuses.stream().filter(s -> s == 409).count();

        assertThat(created).isGreaterThanOrEqualTo(1);
        assertThat(created + conflicts).isEqualTo(threads);

        Account persisted = accountRepository.findById(accountId).orElseThrow();
        BigDecimal expectedReserved = new BigDecimal("100.00").multiply(BigDecimal.valueOf(created));
        assertThat(persisted.getReservedBalance()).isEqualByComparingTo(expectedReserved);
        assertThat(persisted.getAvailableBalance().add(persisted.getReservedBalance()))
                .isEqualByComparingTo("1000.00");
    }

    @Test
    void concurrentCaptureAndReleaseSettlesHoldExactlyOnce() throws Exception {
        HttpResponse<String> holdResp = postJson("/api/accounts/" + accountId + "/holds", """
                {
                  "payment_id": "%s",
                  "amount": 250.00,
                  "currency": "EUR"
                }
                """.formatted(UUID.randomUUID()));
        assertThat(holdResp.statusCode()).isEqualTo(201);
        UUID holdId = extractUuid(HOLD_ID_PATTERN, holdResp.body());

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Integer> capture = pool.submit(() -> {
                ready.countDown();
                start.await();
                return postEmpty("/api/holds/" + holdId + "/capture").statusCode();
            });
            Future<Integer> release = pool.submit(() -> {
                ready.countDown();
                start.await();
                return postEmpty("/api/holds/" + holdId + "/release").statusCode();
            });

            ready.await();
            start.countDown();

            statuses.add(capture.get());
            statuses.add(release.get());
        }

        assertThat(statuses).containsExactlyInAnyOrder(200, 422);

        Account persisted = accountRepository.findById(accountId).orElseThrow();
        assertThat(persisted.getReservedBalance()).isEqualByComparingTo("0.00");
        assertThat(persisted.getAvailableBalance())
                .isIn(new BigDecimal("750.00"), new BigDecimal("1000.00"));
    }

    @Test
    void concurrentCaptureAndNewHoldPreserveBalancesWithoutCorruption() throws Exception {
        HttpResponse<String> holdResp = postJson("/api/accounts/" + accountId + "/holds", """
                {
                  "payment_id": "%s",
                  "amount": 200.00,
                  "currency": "EUR"
                }
                """.formatted(UUID.randomUUID()));
        assertThat(holdResp.statusCode()).isEqualTo(201);
        UUID holdId = extractUuid(HOLD_ID_PATTERN, holdResp.body());

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        int captureStatus;
        int createHoldStatus;

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Integer> capture = pool.submit(() -> {
                ready.countDown();
                start.await();
                return postEmpty("/api/holds/" + holdId + "/capture").statusCode();
            });
            Future<Integer> newHold = pool.submit(() -> {
                ready.countDown();
                start.await();
                return postJson("/api/accounts/" + accountId + "/holds", """
                        {
                          "payment_id": "%s",
                          "amount": 150.00,
                          "currency": "EUR"
                        }
                        """.formatted(UUID.randomUUID())).statusCode();
            });

            ready.await();
            start.countDown();

            captureStatus = capture.get();
            createHoldStatus = newHold.get();
        }

        assertThat(captureStatus).isIn(200, 409);
        assertThat(createHoldStatus).isIn(201, 409);
        assertThat(captureStatus == 200 || createHoldStatus == 201).isTrue();

        Account persisted = accountRepository.findById(accountId).orElseThrow();
        BigDecimal expectedAvailable = createHoldStatus == 201 ? new BigDecimal("650.00") : new BigDecimal("800.00");
        BigDecimal expectedReserved = BigDecimal.ZERO
                .add(captureStatus == 200 ? BigDecimal.ZERO : new BigDecimal("200.00"))
                .add(createHoldStatus == 201 ? new BigDecimal("150.00") : BigDecimal.ZERO);

        assertThat(persisted.getAvailableBalance()).isEqualByComparingTo(expectedAvailable);
        assertThat(persisted.getReservedBalance()).isEqualByComparingTo(expectedReserved);
    }

    private HttpResponse<String> postJson(String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postEmpty(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static UUID extractUuid(Pattern pattern, String json) {
        Matcher matcher = pattern.matcher(json);
        if (!matcher.find()) {
            throw new IllegalStateException("Could not find UUID matching " + pattern + " in: " + json);
        }
        return UUID.fromString(matcher.group(1));
    }
}
