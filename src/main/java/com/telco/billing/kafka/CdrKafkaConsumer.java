package com.telco.billing.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.telco.billing.api.BillingDtos.UsageEventRequest;
import com.telco.billing.service.BillingService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Consumes raw telecom CDR events from Kafka, applies idempotent rating,
 * and routes malformed or unprocessable records to the Dead-Letter Topic (DLT).
 */
@Component
@ConditionalOnProperty(name = "billing.kafka.enabled", havingValue = "true")
public class CdrKafkaConsumer {

    private final BillingService billingService;
    private final ObjectMapper objectMapper;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final String dltTopic;
    private final Counter dltCounter;

    public CdrKafkaConsumer(
            BillingService billingService,
            ObjectMapper objectMapper,
            KafkaTemplate<String, String> kafkaTemplate,
            MeterRegistry meterRegistry,
            @Value("${billing.kafka.dlt-topic:cdr.usage.dlt}") String dltTopic
    ) {
        this.billingService = billingService;
        this.objectMapper = objectMapper;
        this.kafkaTemplate = kafkaTemplate;
        this.dltTopic = dltTopic;
        this.dltCounter = Counter.builder("billing_dlt_routed_total")
                .description("Invalid or unprocessable CDR messages routed to DLT")
                .register(meterRegistry);
    }

    @KafkaListener(topics = "${billing.kafka.raw-topic:cdr.usage.raw}", groupId = "${spring.kafka.consumer.group-id}")
    public void onRawCdr(ConsumerRecord<String, String> record) {
        try {
            UsageEventRequest req = objectMapper.readValue(record.value(), UsageEventRequest.class);
            if (req.eventId() == null || req.eventId().isBlank()
                    || req.subscriberId() == null || req.subscriberId().isBlank()
                    || req.usageType() == null
                    || req.quantity() <= 0) {
                throw new IllegalArgumentException("Invalid CDR payload fields");
            }
            billingService.ingestAndRate(req);
        } catch (Exception ex) {
            routeToDlt(record, ex.getMessage());
        }
    }

    private void routeToDlt(ConsumerRecord<String, String> record, String reason) {
        dltCounter.increment();
        try {
            String envelope = objectMapper.writeValueAsString(Map.of(
                    "originalTopic", record.topic(),
                    "partition", record.partition(),
                    "offset", record.offset(),
                    "reason", reason == null ? "Unknown error" : reason,
                    "rawPayload", record.value() == null ? "" : record.value(),
                    "routedAt", Instant.now().toString()
            ));
            String key = record.key() != null ? record.key() : "unknown";
            kafkaTemplate.send(dltTopic, key, envelope);
        } catch (Exception ignored) {
            // Fallback raw send if JSON envelope creation fails
            kafkaTemplate.send(dltTopic, "unknown", String.valueOf(record.value()));
        }
    }
}
