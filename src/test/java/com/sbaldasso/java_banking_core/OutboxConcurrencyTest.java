package com.sbaldasso.java_banking_core;

import com.sbaldasso.java_banking_core.application.command.EntryCommand;
import com.sbaldasso.java_banking_core.application.command.PostTransactionCommand;
import com.sbaldasso.java_banking_core.application.service.AccountApplicationService;
import com.sbaldasso.java_banking_core.application.service.LedgerApplicationService;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountType;
import com.sbaldasso.java_banking_core.domain.valueobject.EntryType;
import com.sbaldasso.java_banking_core.domain.valueobject.EventType;
import com.sbaldasso.java_banking_core.infrastructure.scheduler.OutboxProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Two application instances poll the outbox at the same time. Each event must
 * be published once. Not @Transactional: each poll must commit on its own.
 */
@SpringBootTest(properties = {
        "ledger.outbox.processor.enabled=true",
        // Keep the scheduler out of the way: the test calls the processor itself
        "ledger.outbox.processor.polling-interval-ms=3600000"
})
@Import(PostgresTestConfig.class)
class OutboxConcurrencyTest {

    @Autowired
    private AccountApplicationService accounts;

    @Autowired
    private LedgerApplicationService ledger;

    @Autowired
    private OutboxProcessor processor;

    @MockitoBean
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Test
    void shouldPublishEachEventOnceWhenTwoInstancesPoll() throws Exception {
        UUID customer = accounts.createAccount(AccountType.ASSET, "BRL").getAccountId();
        UUID funding = accounts.createAccount(AccountType.LIABILITY, "BRL").getAccountId();
        Set<String> ours = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            ours.add(ledger.postTransaction(new PostTransactionCommand(UUID.randomUUID(), EventType.DEPOSIT, List.of(
                    new EntryCommand(customer, new BigDecimal("10"), "BRL", EntryType.DEBIT),
                    new EntryCommand(funding, new BigDecimal("10"), "BRL", EntryType.CREDIT))))
                    .getTransactionId().toString());
        }

        Map<String, Integer> published = new ConcurrentHashMap<>();
        when(kafkaTemplate.send(anyString(), anyString(), any())).thenAnswer(invocation -> {
            Thread.sleep(50); // a slow broker keeps both polls running at the same time
            published.merge(invocation.getArgument(1), 1, Integer::sum);
            return CompletableFuture.completedFuture(null);
        });

        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<?>> polls = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                polls.add(pool.submit(() -> {
                    start.await();
                    processor.processOutboxEvents();
                    return null;
                }));
            }
            for (Future<?> poll : polls) {
                poll.get();
            }
        }

        for (String transactionId : ours) {
            assertEquals(1, published.getOrDefault(transactionId, 0), "publications of " + transactionId);
        }
    }
}
