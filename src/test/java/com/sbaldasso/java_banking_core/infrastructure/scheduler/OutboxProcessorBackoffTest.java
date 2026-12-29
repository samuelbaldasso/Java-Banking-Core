package com.sbaldasso.java_banking_core.infrastructure.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sbaldasso.java_banking_core.infrastructure.persistence.entity.OutboxEventJpaEntity;
import com.sbaldasso.java_banking_core.infrastructure.persistence.entity.OutboxEventJpaEntity.OutboxEventStatus;
import com.sbaldasso.java_banking_core.infrastructure.persistence.repository.OutboxEventRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class OutboxProcessorBackoffTest {

    @Test
    void shouldDoubleTheWaitAfterEachFailureAndThenGiveUp() {
        OutboxEventRepository repository = mock();
        KafkaTemplate<String, Object> kafkaTemplate = mock();
        OutboxProcessor processor = new OutboxProcessor(repository, kafkaTemplate, mock(ObjectMapper.class));
        ReflectionTestUtils.setField(processor, "batchSize", 1);
        ReflectionTestUtils.setField(processor, "maxRetries", 5);
        ReflectionTestUtils.setField(processor, "retryBackoffMs", 10_000L);
        ReflectionTestUtils.setField(processor, "transactionPostedTopic", "posted");

        OutboxEventJpaEntity event = new OutboxEventJpaEntity(UUID.randomUUID(), "TRANSACTION_POSTED", "{}");
        doReturn(List.of(event)).when(repository).findPendingEvents(anyInt());
        when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("Kafka unavailable")));

        for (long expectedSeconds : new long[] { 10, 20, 40, 80 }) {
            Instant before = Instant.now();
            processor.processOutboxEvents();
            Instant after = Instant.now();

            Duration wait = Duration.ofSeconds(expectedSeconds);
            assertFalse(event.getNextAttemptAt().isBefore(before.plus(wait)), "waited less than " + wait);
            assertFalse(event.getNextAttemptAt().isAfter(after.plus(wait)), "waited more than " + wait);
            assertEquals(OutboxEventStatus.PENDING, event.getStatus());
        }

        processor.processOutboxEvents();
        assertEquals(OutboxEventStatus.FAILED, event.getStatus());
    }

    @ParameterizedTest
    @CsvSource({ "10000, 1000", "10000, 65", "9223372036854775807, 1", "9223372036854775807, 2147483646" })
    void shouldWaitAtMostOneHourInsteadOfOverflowing(long backoffMs, int failures) {
        OutboxProcessor processor = new OutboxProcessor(mock(), mock(), mock(ObjectMapper.class));
        ReflectionTestUtils.setField(processor, "retryBackoffMs", backoffMs);

        Duration wait = ReflectionTestUtils.invokeMethod(processor, "backoffAfter", failures);

        assertEquals(Duration.ofHours(1), wait);
    }
}
