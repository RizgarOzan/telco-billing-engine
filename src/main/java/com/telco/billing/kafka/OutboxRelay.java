package com.telco.billing.kafka;

import com.telco.billing.model.OutboxEvent;
import com.telco.billing.model.OutboxEvent.Status;
import com.telco.billing.repository.OutboxEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Polls pending rows from the transactional outbox table and publishes them
 * to Kafka partitioned by subscriberId (aggregateId).
 */
@Component
public class OutboxRelay {

    private static final int MAX_RETRIES = 5;

    private final OutboxEventRepository outboxRepository;
    private final ObjectProvider<KafkaTemplate<String, String>> kafkaTemplateProvider;
    private final boolean relayEnabled;
    private final int batchSize;
    private final Counter publishedCounter;
    private final Counter failedCounter;

    public OutboxRelay(
            OutboxEventRepository outboxRepository,
            ObjectProvider<KafkaTemplate<String, String>> kafkaTemplateProvider,
            MeterRegistry meterRegistry,
            @Value("${billing.outbox.relay-enabled:false}") boolean relayEnabled,
            @Value("${billing.outbox.batch-size:100}") int batchSize
    ) {
        this.outboxRepository = outboxRepository;
        this.kafkaTemplateProvider = kafkaTemplateProvider;
        this.relayEnabled = relayEnabled;
        this.batchSize = batchSize;
        this.publishedCounter = Counter.builder("billing_outbox_published_total")
                .description("Outbox events successfully published to Kafka")
                .register(meterRegistry);
        this.failedCounter = Counter.builder("billing_outbox_failed_total")
                .description("Outbox event publish failures")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${billing.outbox.poll-interval-ms:1000}")
    public void scheduledRelay() {
        if (relayEnabled) {
            relayPendingBatch();
        }
    }

    @Transactional
    public int relayPendingBatch() {
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateProvider.getIfAvailable();
        if (kafkaTemplate == null) {
            return 0;
        }
        List<OutboxEvent> pending = outboxRepository.findByStatusOrderByCreatedAtAsc(
                Status.PENDING, PageRequest.of(0, batchSize));
        int published = 0;
        for (OutboxEvent event : pending) {
            try {
                kafkaTemplate.send(event.getTopic(), event.getAggregateId(), event.getPayload())
                        .get(5, TimeUnit.SECONDS);
                event.markPublished(Instant.now());
                publishedCounter.increment();
                published++;
            } catch (Exception ex) {
                event.recordFailure(MAX_RETRIES);
                failedCounter.increment();
            }
            outboxRepository.save(event);
        }
        return published;
    }
}
