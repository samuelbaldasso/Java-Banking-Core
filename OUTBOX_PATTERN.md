# Transactional Outbox Pattern

## Overview

This system implements the **Transactional Outbox Pattern** to guarantee event delivery to Kafka. This pattern ensures that domain events are never lost, even if the application crashes after committing database transactions.

## The Problem

In a distributed system, we need to:
1. Save data to the database
2. Publish events to Kafka

If we do these as separate operations, we risk **inconsistency**:
- Database commits successfully
- Application crashes before publishing to Kafka
- ❌ **Event is lost forever**

## The Solution

The Transactional Outbox pattern solves this by:

1. **Writing events to a database table (`outbox_events`) in the same transaction as business data**
   - Both ledger entries AND events are saved atomically
   - If the transaction fails, nothing is saved
   - If it succeeds, both are guaranteed to be persisted

2. **Using a separate process to read from the outbox and publish to Kafka**
   - The `OutboxProcessor` polls the outbox table
   - Publishes pending events to Kafka
   - Marks successfully published events as processed
   - Retries failed events with exponential backoff: waits at least 10, 20, 40 and 80 seconds between the 5 attempts, and never more than one hour

## Architecture

```
┌─────────────────────────────────────────────────────────────┐
│                    LedgerApplicationService                 │
│                                                             │
│  1. Save Ledger Entry                                      │
│  2. Save Event to Outbox  ◄── Same Transaction!           │
│     (OutboxService)                                         │
└─────────────────────────────────────────────────────────────┘
                            │
                            │ Commit
                            ▼
                 ┌─────────────────────┐
                 │  PostgreSQL         │
                 │                     │
                 │  • ledger_entries   │
                 │  • outbox_events    │
                 └─────────────────────┘
                            │
                            │ Poll every 1s
                            ▼
                  ┌─────────────────────┐
                  │  OutboxProcessor    │
                  │  (Scheduled Job)    │
                  │                     │
                  │  • Read pending     │
                  │  • Publish to Kafka │
                  │  • Mark processed   │
                  │  • Retry on failure │
                  └─────────────────────┘
                            │
                            │ Publish
                            ▼
                    ┌───────────────┐
                    │    Kafka      │
                    │               │
                    │  • txn-posted │
                    │  • txn-reversed│
                    └───────────────┘
```

## Components

### 1. OutboxEventJpaEntity

Database entity representing events in the outbox:

```java
@Entity
@Table(name = "outbox_events")
public class OutboxEventJpaEntity {
    UUID id;
    UUID aggregateId;        // Transaction ID
    String eventType;        // TRANSACTION_POSTED, TRANSACTION_REVERSED
    String payload;          // JSON serialized event
    Instant createdAt;
    Instant processedAt;     // null until successfully published
    Integer retryCount;
    String lastError;
    OutboxEventStatus status; // PENDING, PROCESSED, FAILED
    Instant nextAttemptAt;   // null until the first failure
}
```

### 2. OutboxService

Application service that saves events to the outbox:

```java
@Service
public class OutboxService {
    public void saveTransactionPostedEvent(LedgerTransaction transaction) {
        // Serialize event to JSON
        // Save to outbox table
        // This happens in the SAME transaction as ledger persistence!
    }
}
```

### 3. OutboxProcessor

Scheduled job that publishes events to Kafka:

```java
@Component
public class OutboxProcessor {
    @Scheduled(fixedDelayString = "${ledger.outbox.processor.polling-interval-ms}")
    @Transactional
    public void processOutboxEvents() {
        // 1. Poll for pending events
        // 2. Publish to Kafka
        // 3. Mark as processed or retry on failure
    }
}
```

### Running More Than One Instance

Every instance runs its own `OutboxProcessor`, and no distributed lock is needed. The query that reads pending events uses `FOR UPDATE SKIP LOCKED`:

```sql
SELECT * FROM outbox_events
WHERE status = 'PENDING'
ORDER BY created_at ASC
LIMIT :limit
FOR UPDATE SKIP LOCKED
```

- Each instance locks the rows it reads until its transaction ends, and the others skip those rows
- If an instance crashes, PostgreSQL releases its locks and another instance picks the events up
- Delivery is still at-least-once: a crash after the publish and before the commit sends the event again
- Events may reach Kafka out of order, because two instances publish different batches at the same time

`OutboxConcurrencyTest` runs two polls at the same time and checks that each event is published once.

## Configuration

In `application.yaml`:

```yaml
ledger:
  outbox:
    processor:
      enabled: true
      polling-interval-ms: 1000  # Poll every second
      batch-size: 20             # Process up to 20 events per batch
      send-timeout-ms: 5000      # Wait up to 5 seconds for Kafka to confirm each event
      max-retries: 5             # Max retry attempts before FAILED
      retry-backoff-ms: 10000    # Wait after the first failure, doubling each time
```

## Delivery Guarantees

### ✅ At-Least-Once Delivery

- Events are **guaranteed to be published** (eventually)
- If Kafka is down, events remain in the outbox and are retried
- Events may be published multiple times if the processor crashes after publishing but before marking as processed

### ⚠️ Idempotency Required

Kafka consumers **MUST** be idempotent:
- Use the `transactionId` as a deduplication key
- Check if you've already processed an event before applying changes

## Monitoring

### Health Metrics

The `OutboxProcessor` logs statistics every minute:

```
Outbox status - Pending: 0, Failed: 0
```

### Failed Events

Events that fail after max retries are marked as `FAILED`. With the default configuration, this happens after Kafka refuses an event for about 2.5 minutes:
- Check the `last_error` column for failure reason
- Requires manual intervention to republish

Query failed events:
```sql
SELECT * FROM outbox_events 
WHERE status = 'FAILED' 
ORDER BY created_at DESC;
```

## Testing

See `OutboxIntegrationTest.java` for comprehensive tests covering:
- ✅ Events saved in same transaction
- ✅ Successful publishing to Kafka
- ✅ Retry logic on failures
- ✅ Failed event handling
- ✅ Batch processing

## Advantages

1. **Guaranteed Delivery**: Events are never lost
2. **Consistency**: Ledger and events are always in sync
3. **Resilience**: Survives application crashes
4. **Decoupling**: Event publishing doesn't slow down business logic
5. **Observability**: Failed events are visible in the database

## Trade-offs

1. **Latency**: Events are published asynchronously (1-second delay by default). With 20 events per poll, one instance publishes about 20 events per second at most
2. **At-Least-Once**: Consumers must handle duplicate events
3. **Database Load**: Additional table to maintain and poll
4. **Complexity**: More moving parts than direct publishing
5. **Long transactions when Kafka is slow**: The processor keeps the database transaction and the row locks open while it waits for Kafka to confirm each event. A poll stops at the first event that takes more than 5 seconds. In the worst case, 20 events that each take just under 5 seconds hold the transaction for about 100 seconds. An event that timed out may still reach Kafka later, so it can be delivered twice

## Future Enhancements

### Debezium (Change Data Capture)

For high-throughput systems, consider migrating to **Debezium**:
- Reads database transaction log directly
- Publishes events in real-time
- Lower latency than polling
- Same outbox table structure (no code changes needed!)

## References

- [Microservices Pattern: Transactional Outbox](https://microservices.io/patterns/data/transactional-outbox.html)
- [Debezium Outbox Event Router](https://debezium.io/documentation/reference/transformations/outbox-event-router.html)
