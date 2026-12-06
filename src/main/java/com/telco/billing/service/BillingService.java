package com.telco.billing.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.telco.billing.api.BillingDtos.CreateSubscriberRequest;
import com.telco.billing.api.BillingDtos.RatedOutboxPayload;
import com.telco.billing.api.BillingDtos.RatingResponse;
import com.telco.billing.api.BillingDtos.SubscriberLedgerResponse;
import com.telco.billing.api.BillingDtos.UsageEventRequest;
import com.telco.billing.domain.RatingEngine;
import com.telco.billing.domain.RatingEngine.RatingOutcome;
import com.telco.billing.domain.RatingEngine.TariffPlan;
import com.telco.billing.model.OutboxEvent;
import com.telco.billing.model.SubscriberAccount;
import com.telco.billing.model.UsageRecord;
import com.telco.billing.repository.OutboxEventRepository;
import com.telco.billing.repository.SubscriberRepository;
import com.telco.billing.repository.UsageRecordRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BillingService {

    public static class RateLimitExceededException extends RuntimeException {
        public RateLimitExceededException(String subscriberId) {
            super("CDR burst rate limit exceeded for subscriber: " + subscriberId);
        }
    }

    private static final int MAX_OPTIMISTIC_RETRIES = 25;

    private final RatingEngine ratingEngine = new RatingEngine();
    private final SubscriberRepository subscriberRepository;
    private final UsageRecordRepository usageRecordRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final SubscriberRateGuard rateGuard;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate txTemplate;
    private final String ratedTopic;

    private final Counter ratedCounter;
    private final Counter duplicateCounter;
    private final Counter rateLimitedCounter;
    private final Timer ratingTimer;

    public BillingService(
            SubscriberRepository subscriberRepository,
            UsageRecordRepository usageRecordRepository,
            OutboxEventRepository outboxEventRepository,
            SubscriberRateGuard rateGuard,
            ObjectMapper objectMapper,
            PlatformTransactionManager txManager,
            MeterRegistry meterRegistry,
            @Value("${billing.kafka.rated-topic:billing.rated.events}") String ratedTopic
    ) {
        this.subscriberRepository = subscriberRepository;
        this.usageRecordRepository = usageRecordRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.rateGuard = rateGuard;
        this.objectMapper = objectMapper;
        this.txTemplate = new TransactionTemplate(txManager);
        this.ratedTopic = ratedTopic;

        this.ratedCounter = Counter.builder("billing_cdr_rated_total")
                .description("Total unique CDR usage events rated")
                .register(meterRegistry);
        this.duplicateCounter = Counter.builder("billing_duplicate_blocked_total")
                .description("Duplicate CDR usage events blocked by idempotency key")
                .register(meterRegistry);
        this.rateLimitedCounter = Counter.builder("billing_rate_limited_total")
                .description("CDR usage events rejected by sliding-window burst guard")
                .register(meterRegistry);
        this.ratingTimer = Timer.builder("billing_rating_duration_seconds")
                .description("End-to-end rating transaction duration")
                .publishPercentileHistogram()
                .register(meterRegistry);
    }

    public SubscriberLedgerResponse createSubscriber(CreateSubscriberRequest req) {
        TariffPlan plan = ratingEngine.resolvePlan(req.planCode());
        Instant now = Instant.now();
        SubscriberAccount account = new SubscriberAccount(
                req.subscriberId(),
                req.msisdn(),
                plan.planCode(),
                req.initialBalanceMinorUnits(),
                plan.includedVoiceMinutes(),
                plan.includedDataMb(),
                plan.includedSms(),
                now
        );
        SubscriberAccount saved = txTemplate.execute(status -> subscriberRepository.saveAndFlush(account));
        return toLedger(saved, List.of());
    }

    public SubscriberLedgerResponse getLedger(String subscriberId) {
        SubscriberAccount account = subscriberRepository.findById(subscriberId)
                .orElseThrow(() -> new NoSuchElementException("Subscriber not found: " + subscriberId));
        List<RatingResponse> recent = usageRecordRepository
                .findTop50BySubscriberIdOrderByRatedAtDesc(subscriberId)
                .stream()
                .map(r -> toResponse(r, false))
                .toList();
        return toLedger(account, recent);
    }

    public RatingResponse ingestAndRate(UsageEventRequest req) {
        return ratingTimer.record(() -> executeWithRetries(req));
    }

    private RatingResponse executeWithRetries(UsageEventRequest req) {
        if (!rateGuard.tryAcquire(req.subscriberId(), req.eventId())) {
            rateLimitedCounter.increment();
            throw new RateLimitExceededException(req.subscriberId());
        }

        for (int attempt = 1; attempt <= MAX_OPTIMISTIC_RETRIES; attempt++) {
            try {
                return txTemplate.execute(status -> rateOnceInTransaction(req));
            } catch (OptimisticLockingFailureException conflict) {
                if (attempt == MAX_OPTIMISTIC_RETRIES) {
                    throw conflict;
                }
                try {
                    Thread.sleep(Math.min(20L, attempt * 2L));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw conflict;
                }
            } catch (DataIntegrityViolationException duplicateRace) {
                // Concurrent duplicate event_id raced past the read check; return stored record
                UsageRecord existing = usageRecordRepository.findById(req.eventId())
                        .orElseThrow(() -> duplicateRace);
                duplicateCounter.increment();
                return toResponse(existing, true);
            }
        }
        throw new IllegalStateException("Unreachable retry exit");
    }

    private RatingResponse rateOnceInTransaction(UsageEventRequest req) {
        UsageRecord existing = usageRecordRepository.findById(req.eventId()).orElse(null);
        if (existing != null) {
            duplicateCounter.increment();
            return toResponse(existing, true);
        }

        SubscriberAccount account = subscriberRepository.findById(req.subscriberId())
                .orElseThrow(() -> new NoSuchElementException("Subscriber not found: " + req.subscriberId()));

        long currentBundle = account.getRemainingBundle(req.usageType());
        RatingOutcome outcome = ratingEngine.rate(
                account.getPlanCode(),
                req.usageType(),
                req.quantity(),
                currentBundle,
                req.roaming()
        );

        Instant now = Instant.now();
        account.applyCharge(req.usageType(), outcome.remainingBundleAfter(), outcome.chargeMinorUnits(), now);
        subscriberRepository.saveAndFlush(account);

        UsageRecord record = new UsageRecord(
                req.eventId(),
                req.subscriberId(),
                req.usageType(),
                req.quantity(),
                req.roaming(),
                outcome.coveredByBundle(),
                outcome.billableUnits(),
                outcome.chargeMinorUnits(),
                account.getBalanceMinorUnits(),
                now
        );
        usageRecordRepository.saveAndFlush(record);

        RatedOutboxPayload payloadObj = new RatedOutboxPayload(
                record.getEventId(),
                record.getSubscriberId(),
                record.getUsageType(),
                record.getQuantity(),
                record.isRoaming(),
                record.getChargeMinorUnits(),
                record.getBalanceAfterMinorUnits(),
                record.getRatedAt()
        );
        String payloadJson = serialize(payloadObj);
        OutboxEvent outbox = new OutboxEvent(
                record.getSubscriberId(),
                "USAGE_RATED",
                ratedTopic,
                payloadJson,
                now
        );
        outboxEventRepository.save(outbox);

        ratedCounter.increment();
        return toResponse(record, false);
    }

    private String serialize(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize outbox payload", e);
        }
    }

    private RatingResponse toResponse(UsageRecord r, boolean duplicate) {
        return new RatingResponse(
                r.getEventId(),
                r.getSubscriberId(),
                r.getUsageType(),
                r.getQuantity(),
                r.isRoaming(),
                duplicate,
                r.getCoveredByBundle(),
                r.getBillableUnits(),
                r.getChargeMinorUnits(),
                r.getBalanceAfterMinorUnits(),
                r.getRatedAt()
        );
    }

    private SubscriberLedgerResponse toLedger(SubscriberAccount a, List<RatingResponse> recent) {
        return new SubscriberLedgerResponse(
                a.getSubscriberId(),
                a.getMsisdn(),
                a.getPlanCode(),
                a.getBalanceMinorUnits(),
                a.getIncludedVoiceRemaining(),
                a.getIncludedDataMbRemaining(),
                a.getIncludedSmsRemaining(),
                a.getVersion(),
                recent
        );
    }
}
