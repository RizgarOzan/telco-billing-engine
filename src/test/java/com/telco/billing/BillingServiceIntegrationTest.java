package com.telco.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.telco.billing.api.BillingDtos.CreateSubscriberRequest;
import com.telco.billing.api.BillingDtos.RatingResponse;
import com.telco.billing.api.BillingDtos.SubscriberLedgerResponse;
import com.telco.billing.api.BillingDtos.UsageEventRequest;
import com.telco.billing.domain.RatingEngine.UsageType;
import com.telco.billing.model.OutboxEvent.Status;
import com.telco.billing.repository.OutboxEventRepository;
import com.telco.billing.service.BillingService;
import com.telco.billing.service.SubscriberRateGuard;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
class BillingServiceIntegrationTest {

    @Autowired
    private BillingService billingService;

    @Autowired
    private OutboxEventRepository outboxRepository;

    @Autowired
    private SubscriberRateGuard rateGuard;

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void resetGuard() {
        rateGuard.resetLocal();
    }

    @Test
    void idempotencyPreventsDoubleBillingAndCreatesSingleOutboxEvent() {
        billingService.createSubscriber(new CreateSubscriberRequest(
                "sub-idem-1", "+905551000001", "PREPAID_STD", 100_000));
        long outboxBefore = outboxRepository.countByStatus(Status.PENDING);

        UsageEventRequest req = new UsageEventRequest("evt-idem-001", "sub-idem-1", UsageType.VOICE, 600, false);
        RatingResponse first = billingService.ingestAndRate(req);
        RatingResponse replay = billingService.ingestAndRate(req);

        // 500 covered by bundle, 100 billable * 95 = 9500 minor units
        assertThat(first.duplicate()).isFalse();
        assertThat(first.chargeMinorUnits()).isEqualTo(9_500);
        assertThat(first.balanceAfterMinorUnits()).isEqualTo(90_500);

        assertThat(replay.duplicate()).isTrue();
        assertThat(replay.chargeMinorUnits()).isEqualTo(9_500);
        assertThat(replay.balanceAfterMinorUnits()).isEqualTo(90_500);

        SubscriberLedgerResponse ledger = billingService.getLedger("sub-idem-1");
        assertThat(ledger.balanceMinorUnits()).isEqualTo(90_500);
        assertThat(outboxRepository.countByStatus(Status.PENDING)).isEqualTo(outboxBefore + 1);
    }

    @Test
    void concurrentUsageForSameSubscriberPreservesExactLedgerViaOptimisticRetry() throws Exception {
        billingService.createSubscriber(new CreateSubscriberRequest(
                "sub-conc-1", "+905551000002", "PREPAID_STD", 500_000));

        // Exhaust SMS bundle (250) first so every concurrent roaming SMS charges exact amount
        // PREPAID_STD SMS = 45, roaming 2.50 -> 2 SMS * 45 * 2.5 = 225 minor units per event
        int workers = 8;
        int totalEvents = 24;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Callable<RatingResponse>> tasks = new ArrayList<>();
            for (int i = 0; i < totalEvents; i++) {
                final String id = "evt-conc-" + i;
                tasks.add(() -> billingService.ingestAndRate(
                        new UsageEventRequest(id, "sub-conc-1", UsageType.SMS, 2, true)));
            }
            List<Future<RatingResponse>> futures = pool.invokeAll(tasks);
            for (Future<RatingResponse> f : futures) {
                RatingResponse res = f.get();
                assertThat(res.duplicate()).isFalse();
                assertThat(res.chargeMinorUnits()).isEqualTo(225);
            }
        } finally {
            pool.shutdownNow();
        }

        SubscriberLedgerResponse ledger = billingService.getLedger("sub-conc-1");
        assertThat(ledger.balanceMinorUnits()).isEqualTo(500_000L - (totalEvents * 225L));
    }

    @Test
    void restApiAndPrometheusActuatorEndpointsWorkEndToEnd() throws Exception {
        mockMvc.perform(post("/api/v1/subscribers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "subscriberId": "sub-api-1",
                                  "msisdn": "+905551000003",
                                  "planCode": "POSTPAID_5G",
                                  "initialBalanceMinorUnits": 50000
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.subscriberId").value("sub-api-1"));

        mockMvc.perform(post("/api/v1/usage")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "eventId": "evt-api-1",
                                  "subscriberId": "sub-api-1",
                                  "usageType": "DATA",
                                  "quantity": 100,
                                  "roaming": true
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.chargeMinorUnits").value(350))
                .andExpect(jsonPath("$.duplicate").value(false));

        mockMvc.perform(post("/api/v1/usage")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "eventId": "evt-api-1",
                                  "subscriberId": "sub-api-1",
                                  "usageType": "DATA",
                                  "quantity": 100,
                                  "roaming": true
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));

        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk());

        String prom = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThat(prom).contains("billing_cdr_rated_total");
        assertThat(prom).contains("billing_duplicate_blocked_total");
    }

    @Test
    void measuredThroughputAndLatencyBenchmark() {
        billingService.createSubscriber(new CreateSubscriberRequest(
                "sub-bench-1", "+905551000099", "ENTERPRISE_UNLIMITED", 10_000_000));

        // Warmup
        for (int i = 0; i < 50; i++) {
            billingService.ingestAndRate(new UsageEventRequest(
                    "warm-" + i, "sub-bench-1", UsageType.DATA, 50, false));
        }

        int n = 500;
        long[] latenciesNs = new long[n];
        long startAll = System.nanoTime();
        for (int i = 0; i < n; i++) {
            long t0 = System.nanoTime();
            billingService.ingestAndRate(new UsageEventRequest(
                    "bench-" + i, "sub-bench-1", UsageType.DATA, 100, (i % 5 == 0)));
            latenciesNs[i] = System.nanoTime() - t0;
        }
        long elapsedNs = System.nanoTime() - startAll;

        Arrays.sort(latenciesNs);
        double secs = elapsedNs / 1_000_000_000.0;
        double throughput = n / secs;
        double p50Ms = latenciesNs[(int) (n * 0.50)] / 1_000_000.0;
        double p95Ms = latenciesNs[(int) (n * 0.95)] / 1_000_000.0;
        double p99Ms = latenciesNs[(int) (n * 0.99)] / 1_000_000.0;

        System.out.printf(Locale.US, "BENCHMARK_RESULT events=%d elapsed_s=%.3f throughput_ops_s=%.1f p50_ms=%.3f p95_ms=%.3f p99_ms=%.3f%n",
                n, secs, throughput, p50Ms, p95Ms, p99Ms);

        assertThat(throughput).isGreaterThan(50.0);
    }
}
