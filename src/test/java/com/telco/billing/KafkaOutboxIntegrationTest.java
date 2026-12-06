package com.telco.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.telco.billing.api.BillingDtos.CreateSubscriberRequest;
import com.telco.billing.api.BillingDtos.SubscriberLedgerResponse;
import com.telco.billing.kafka.OutboxRelay;
import com.telco.billing.service.BillingService;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest
@EmbeddedKafka(
        partitions = 1,
        topics = {"cdr.usage.raw", "billing.rated.events", "cdr.usage.dlt"}
)
@TestPropertySource(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "billing.kafka.enabled=true",
        "billing.outbox.relay-enabled=false"
})
class KafkaOutboxIntegrationTest {

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private BillingService billingService;

    @Autowired
    private OutboxRelay outboxRelay;

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Test
    void rawCdrConsumedIdempotentlyOutboxRelayedAndPoisonRoutedToDlt() throws Exception {
        billingService.createSubscriber(new CreateSubscriberRequest(
                "sub-kafka-1", "+905559990001", "PREPAID_STD", 20_000));

        String validCdr = """
                {
                  "eventId": "evt-k-001",
                  "subscriberId": "sub-kafka-1",
                  "usageType": "VOICE",
                  "quantity": 10,
                  "roaming": true
                }
                """;
        // Send same event twice to simulate at-least-once Kafka redelivery
        kafkaTemplate.send("cdr.usage.raw", "sub-kafka-1", validCdr).get();
        kafkaTemplate.send("cdr.usage.raw", "sub-kafka-1", validCdr).get();

        // Send poison payload (unknown subscriber / malformed)
        kafkaTemplate.send("cdr.usage.raw", "sub-bad", "{not-valid-json").get();

        // Wait until valid CDR is consumed and rated (10 * 95 * 2.5 = 2375)
        long deadline = System.currentTimeMillis() + 10_000;
        SubscriberLedgerResponse ledger = null;
        while (System.currentTimeMillis() < deadline) {
            ledger = billingService.getLedger("sub-kafka-1");
            if (ledger.balanceMinorUnits() == 20_000 - 2_375) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(ledger).isNotNull();
        assertThat(ledger.balanceMinorUnits()).isEqualTo(17_625);

        // Relay all pending transactional outbox rows to Kafka billing.rated.events
        int published = 0;
        int batch;
        while ((batch = outboxRelay.relayPendingBatch()) > 0) {
            published += batch;
        }
        assertThat(published).isGreaterThanOrEqualTo(1);

        Map<String, Object> consumerProps = KafkaTestUtils.consumerProps("verify-group", "true", embeddedKafka);
        consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        DefaultKafkaConsumerFactory<String, String> cf = new DefaultKafkaConsumerFactory<>(
                consumerProps, new StringDeserializer(), new StringDeserializer());

        try (Consumer<String, String> consumer = cf.createConsumer()) {
            consumer.subscribe(List.of("billing.rated.events", "cdr.usage.dlt"));
            boolean sawRated = false;
            boolean sawDlt = false;
            long pollUntil = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < pollUntil && !(sawRated && sawDlt)) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(250));
                records.forEach(r -> {
                    // checked below
                });
                for (var r : records) {
                    if ("billing.rated.events".equals(r.topic()) && r.value().contains("evt-k-001")) {
                        sawRated = true;
                    }
                    if ("cdr.usage.dlt".equals(r.topic()) && r.value().contains("not-valid-json")) {
                        sawDlt = true;
                    }
                }
            }
            assertThat(sawRated).as("Outbox relay published rated event to billing.rated.events").isTrue();
            assertThat(sawDlt).as("Malformed CDR routed to cdr.usage.dlt").isTrue();
        }
    }
}
