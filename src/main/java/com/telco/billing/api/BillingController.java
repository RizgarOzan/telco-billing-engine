package com.telco.billing.api;

import com.telco.billing.api.BillingDtos.CreateSubscriberRequest;
import com.telco.billing.api.BillingDtos.RatingResponse;
import com.telco.billing.api.BillingDtos.SubscriberLedgerResponse;
import com.telco.billing.api.BillingDtos.UsageEventRequest;
import com.telco.billing.model.OutboxEvent.Status;
import com.telco.billing.repository.OutboxEventRepository;
import com.telco.billing.service.BillingService;
import com.telco.billing.service.BillingService.RateLimitExceededException;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class BillingController {

    private final BillingService billingService;
    private final OutboxEventRepository outboxEventRepository;

    public BillingController(BillingService billingService, OutboxEventRepository outboxEventRepository) {
        this.billingService = billingService;
        this.outboxEventRepository = outboxEventRepository;
    }

    @PostMapping("/subscribers")
    public ResponseEntity<SubscriberLedgerResponse> createSubscriber(@Valid @RequestBody CreateSubscriberRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(billingService.createSubscriber(req));
    }

    @GetMapping("/subscribers/{subscriberId}/ledger")
    public ResponseEntity<SubscriberLedgerResponse> getLedger(@PathVariable String subscriberId) {
        return ResponseEntity.ok(billingService.getLedger(subscriberId));
    }

    @PostMapping("/usage")
    public ResponseEntity<RatingResponse> ingestUsage(@Valid @RequestBody UsageEventRequest req) {
        RatingResponse res = billingService.ingestAndRate(req);
        HttpStatus status = res.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(res);
    }

    @GetMapping("/outbox/stats")
    public ResponseEntity<Map<String, Long>> outboxStats() {
        return ResponseEntity.ok(Map.of(
                "pending", outboxEventRepository.countByStatus(Status.PENDING),
                "published", outboxEventRepository.countByStatus(Status.PUBLISHED),
                "failed", outboxEventRepository.countByStatus(Status.FAILED)
        ));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> handleNotFound(NoSuchElementException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<Map<String, String>> handleRateLimit(RateLimitExceededException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", ex.getMessage()));
    }
}
