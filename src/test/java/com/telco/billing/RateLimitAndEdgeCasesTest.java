package com.telco.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.telco.billing.api.BillingDtos.CreateSubscriberRequest;
import com.telco.billing.api.BillingDtos.SubscriberLedgerResponse;
import com.telco.billing.api.BillingDtos.UsageEventRequest;
import com.telco.billing.domain.RatingEngine.UsageType;
import com.telco.billing.model.OutboxEvent;
import com.telco.billing.model.OutboxEvent.Status;
import com.telco.billing.service.BillingService;
import com.telco.billing.service.SubscriberRateGuard;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "billing.rate-limit.max-events-per-window=3",
        "billing.rate-limit.window-seconds=60"
})
class RateLimitAndEdgeCasesTest {

    @Autowired
    private BillingService billingService;

    @Autowired
    private SubscriberRateGuard rateGuard;

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void resetGuard() {
        rateGuard.resetLocal();
    }

    @Test
    void slidingWindowRateLimitReturns429OnBurst() throws Exception {
        billingService.createSubscriber(new CreateSubscriberRequest(
                "sub-rl-1", "+905552000001", "PREPAID_STD", 50_000));

        for (int i = 1; i <= 3; i++) {
            mockMvc.perform(post("/api/v1/usage")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "eventId": "evt-rl-%d",
                                      "subscriberId": "sub-rl-1",
                                      "usageType": "SMS",
                                      "quantity": 1,
                                      "roaming": false
                                    }
                                    """.formatted(i)))
                    .andExpect(status().isCreated());
        }

        mockMvc.perform(post("/api/v1/usage")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "eventId": "evt-rl-4",
                                  "subscriberId": "sub-rl-1",
                                  "usageType": "SMS",
                                  "quantity": 1,
                                  "roaming": false
                                }
                                """))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void unknownSubscriberReturns404OnLedgerAndUsage() throws Exception {
        mockMvc.perform(get("/api/v1/subscribers/does-not-exist/ledger"))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/usage")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "eventId": "evt-404-1",
                                  "subscriberId": "does-not-exist",
                                  "usageType": "VOICE",
                                  "quantity": 5,
                                  "roaming": false
                                }
                                """))
                .andExpect(status().isNotFound());
    }

    @Test
    void invalidPayloadReturns400BadRequest() throws Exception {
        mockMvc.perform(post("/api/v1/usage")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "eventId": "evt-bad-1",
                                  "subscriberId": "sub-rl-1",
                                  "usageType": "DATA",
                                  "quantity": 0,
                                  "roaming": false
                                }
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void outboxEventTransitionsToFailedAfterMaxRetries() {
        OutboxEvent evt = new OutboxEvent("sub-1", "USAGE_RATED", "billing.rated.events", "{}", Instant.now());
        assertThat(evt.getStatus()).isEqualTo(Status.PENDING);
        for (int i = 0; i < 4; i++) {
            evt.recordFailure(5);
            assertThat(evt.getStatus()).isEqualTo(Status.PENDING);
        }
        evt.recordFailure(5);
        assertThat(evt.getRetryCount()).isEqualTo(5);
        assertThat(evt.getStatus()).isEqualTo(Status.FAILED);
    }

    @Test
    void ledgerReturnsRecentUsageHistoryAndOutboxStatsEndpointResponds() throws Exception {
        billingService.createSubscriber(new CreateSubscriberRequest(
                "sub-hist-1", "+905552000002", "ENTERPRISE_UNLIMITED", 100_000));
        billingService.ingestAndRate(new UsageEventRequest("evt-h-1", "sub-hist-1", UsageType.VOICE, 15, false));
        billingService.ingestAndRate(new UsageEventRequest("evt-h-2", "sub-hist-1", UsageType.DATA, 500, true));

        SubscriberLedgerResponse ledger = billingService.getLedger("sub-hist-1");
        assertThat(ledger.recentUsage()).hasSize(2);

        mockMvc.perform(get("/api/v1/outbox/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pending").isNumber())
                .andExpect(jsonPath("$.published").isNumber())
                .andExpect(jsonPath("$.failed").isNumber());
    }
}
