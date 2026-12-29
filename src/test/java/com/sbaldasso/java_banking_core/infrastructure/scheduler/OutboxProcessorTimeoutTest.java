package com.sbaldasso.java_banking_core.infrastructure.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sbaldasso.java_banking_core.infrastructure.persistence.entity.OutboxEventJpaEntity;
import com.sbaldasso.java_banking_core.infrastructure.persistence.entity.OutboxEventJpaEntity.OutboxEventStatus;
import com.sbaldasso.java_banking_core.infrastructure.persistence.repository.OutboxEventRepository;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * The processor holds row locks while it waits for Kafka, so it must not wait
 * for long.
 */
class OutboxProcessorTimeoutTest {

    private final OutboxEventRepository repository = mock();
    private final KafkaTemplate<String, Object> kafkaTemplate = mock();
    private final OutboxProcessor processor = new OutboxProcessor(repository, kafkaTemplate, mock(ObjectMapper.class));

    private final OutboxEventJpaEntity first = event();
    private final OutboxEventJpaEntity second = event();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(processor, "batchSize", 20);
        ReflectionTestUtils.setField(processor, "maxRetries", 5);
        ReflectionTestUtils.setField(processor, "sendTimeoutMs", 50L);
        ReflectionTestUtils.setField(processor, "transactionPostedTopic", "posted");
        doReturn(List.of(first, second)).when(repository).findPendingEvents(anyInt());
    }

    @Test
    void shouldStopThePollWhenKafkaDoesNotConfirmInTime() {
        when(kafkaTemplate.send(anyString(), anyString(), any())).thenReturn(new CompletableFuture<>());

        assertTimeoutPreemptively(Duration.ofSeconds(5), processor::processOutboxEvents);

        verify(kafkaTemplate, times(1)).send(anyString(), anyString(), any());
        assertEquals(1, first.getRetryCount());
        assertEquals("Kafka did not confirm the event within 50 ms", first.getLastError());
        assertEquals(0, second.getRetryCount());
    }

    @Test
    void shouldStopThePollWhenNoBrokerIsReachable() {
        when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenThrow(new KafkaException("Send failed", new TimeoutException("Topic not present in metadata")));

        processor.processOutboxEvents();

        verify(kafkaTemplate, times(1)).send(anyString(), anyString(), any());
        assertEquals(1, first.getRetryCount());
        assertEquals(0, second.getRetryCount());
    }

    @Test
    void shouldContinueWithTheNextEventWhenOnlyOneIsRefused() {
        when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("Record too large")))
                .thenReturn(CompletableFuture.completedFuture(null));

        processor.processOutboxEvents();

        assertEquals(OutboxEventStatus.PENDING, first.getStatus());
        assertEquals(1, first.getRetryCount());
        assertEquals(OutboxEventStatus.PROCESSED, second.getStatus());
    }

    private static OutboxEventJpaEntity event() {
        return new OutboxEventJpaEntity(UUID.randomUUID(), "TRANSACTION_POSTED", "{}");
    }
}
