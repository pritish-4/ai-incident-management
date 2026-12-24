package com.incidentlab.notifications;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.time.DateTimeException;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class NotificationConsumer {
    private static final Logger LOG = LoggerFactory.getLogger(NotificationConsumer.class);
    private final NotificationRepository repository;
    private final ObjectReader reader;
    private final String topic;
    private final Map<String, Object> config;
    private final String engineer;
    private final String commander;
    private KafkaConsumer<byte[], byte[]> consumer;
    private boolean stopped;

    NotificationConsumer(NotificationRepository repository, ObjectMapper json,
                         @Value("${notifications.bootstrap-servers}") String bootstrap,
                         @Value("${notifications.topic}") String topic,
                         @Value("${notifications.group}") String group,
                         @Value("${notifications.engineer}") String engineer,
                         @Value("${notifications.commander}") String commander) {
        this.repository = repository;
        this.reader = json.readerFor(JsonNode.class).with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.topic = topic;
        this.config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap,
                ConsumerConfig.GROUP_ID_CONFIG, group,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 20,
                ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false,
                ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        this.engineer = demoAddress(engineer);
        this.commander = demoAddress(commander);
    }

    @Scheduled(fixedDelay = 1000)
    synchronized void receive() {
        if (stopped) {
            return;
        }
        try {
            if (consumer == null) {
                consumer = new KafkaConsumer<>(config, new ByteArrayDeserializer(), new ByteArrayDeserializer());
                consumer.subscribe(List.of(topic));
            }
            var records = consumer.poll(Duration.ofMillis(500));
            for (var record : records) {
                NotificationEvent event = decode(record.key(), record.value());
                if (event == null) {
                    LOG.warn("Discarding invalid notification at partition {} offset {}", record.partition(), record.offset());
                } else {
                    String recipient = event.type() == NotificationEvent.Type.ALERT_FIRING ? engineer : commander;
                    repository.enqueue(event, recipient);
                }
            }
            if (!records.isEmpty()) {
                consumer.commitSync(Duration.ofSeconds(3));
            }
        } catch (RuntimeException failure) {
            // A new consumer resumes at the last committed offsets after a partial batch failure.
            LOG.warn("Notification intake did not finish and will retry ({})", failure.getClass().getSimpleName());
            closeConsumer();
        }
    }

    private NotificationEvent decode(byte[] key, byte[] value) {
        if (key == null || key.length > 40 || value == null || value.length > 2048) {
            return null;
        }
        try {
            return NotificationEvent.parse(key, reader.readValue(value));
        } catch (IOException | DateTimeException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private static String demoAddress(String address) {
        if (address.length() > 254
                || !address.matches("[A-Za-z0-9](?:[A-Za-z0-9_+.-]{0,62}[A-Za-z0-9])?@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.test")) {
            throw new IllegalArgumentException("Notification recipients must be fictional .test addresses.");
        }
        return address;
    }

    @PreDestroy
    synchronized void stop() {
        stopped = true;
        closeConsumer();
    }

    private void closeConsumer() {
        if (consumer != null) {
            try {
                consumer.close(Duration.ofSeconds(1));
            } catch (RuntimeException failure) {
                LOG.warn("Notification consumer could not close cleanly ({})", failure.getClass().getSimpleName());
            } finally {
                consumer = null;
            }
        }
    }
}
