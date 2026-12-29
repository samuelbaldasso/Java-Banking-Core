![CI](https://github.com/samuelbaldasso/Java-Banking-Core/actions/workflows/ci.yml/badge.svg)

# Banking Ledger

Double-entry ledger in Java 21 and Spring Boot. Learning project, not used in production.

## The problem

A ledger has to stay correct when requests are retried, arrive at the same time, or fail halfway. This project records money movements as balanced debit and credit entries, never edits an entry after it is posted, and derives every balance from those entries.

It exposes a REST API for accounts, transactions, reversals and balances, secured with JWTs from Keycloak, and stores data in PostgreSQL.

## Run it

You need JDK 21+ and Docker. In a Bash shell:

```bash
docker compose up -d db keycloak kafka
export SPRING_DATASOURCE_PASSWORD=password
export ENCRYPTION_KEY=replace-with-a-long-secret
./mvnw spring-boot:run
```

The app does not start without `ENCRYPTION_KEY`. Keep using the same key: account numbers saved with one key cannot be read with another.

`http://localhost:8080/actuator/health` is public. Every other endpoint needs a token: see [KEYCLOAK_SETUP.md](./KEYCLOAK_SETUP.md) and [AUTHENTICATION.md](./AUTHENTICATION.md).

To run the tests, which start their own PostgreSQL in Docker: `./mvnw test`.

## Key decisions

**Lock rows instead of retrying.** Posting a transaction locks its accounts with `SELECT ... FOR UPDATE`, always in UUID order so that two transfers between the same accounts cannot deadlock. The funds check runs while the locks are held; otherwise two transfers could read the same balance and spend it twice. The cost is throughput: transactions on the same account run one at a time.

**Correct with reversals, not updates.** Posted entries are never changed. A reversal is a new transaction with the debits and credits swapped, so the history of a mistake stays visible. A reversal is refused if the account that received the money no longer has it.

**Accept retries, refuse reuse.** The client sends an `externalId` with each transaction. If the same request arrives again, even at the same moment, it gets the original transaction back, with status 200 instead of 201. If the `externalId` comes with different content, the API answers 409.

**Save events with the data (transactional outbox).** Each transaction writes its event to an `outbox_events` table in the same database transaction, and a scheduled job publishes it to Kafka. A crash between the commit and the publish does not lose the event, but consumers may receive it twice. Details in [OUTBOX_PATTERN.md](./OUTBOX_PATTERN.md).

**Check who owns the money, not only the role.** Each account stores its owner, the `sub` claim of a token. A `USER` can read only their own accounts, and can move money only out of them. Balanced entries are not enough: a deposit debits an asset and credits a liability, so both balances go up. A `USER` transaction must therefore take from their accounts exactly what it adds to others, and only an `ADMIN` can bring money in. Tests: [`AccountOwnershipIntegrationTest`](./src/test/java/com/sbaldasso/java_banking_core/AccountOwnershipIntegrationTest.java).

**Encrypt account numbers in the application.** An account can have an `accountNumber`. It is encrypted with Jasypt (`PBEWITHHMACSHA512ANDAES_256`) before it reaches the database, and the API only returns the last two characters. Each value has a random salt, so the database cannot search by account number.

## A bug I found and fixed

Two requests to reverse the same transaction, sent at the same moment, both succeeded, and the money was returned twice.

The rule "a reversed transaction cannot be reversed again" already existed in the domain, but both requests read the status as `POSTED` before either one committed. I wrote a test that releases two threads from a `CyclicBarrier` against a real PostgreSQL. It failed 10 times out of 10.

The fix was to lock the row that both requests share: the original transaction. The second request now waits, reads `REVERSED`, and is refused by the existing rule. The same test passes 10 times out of 10.

The same approach exposed two more bugs: concurrent duplicate requests got a database error instead of the existing transaction, and a transfer from an empty account was accepted. All three are covered by [`LedgerConcurrencyTest`](./src/test/java/com/sbaldasso/java_banking_core/LedgerConcurrencyTest.java).

## Load test

20 clients post transfers for 30 seconds, each waiting for its answer before sending the next one:

| Scenario | Transfers/s | p50 | p95 | p99 |
|---|---|---|---|---|
| Random pairs out of 200 accounts | 325 | 56 ms | 96 ms | 118 ms |
| Every transfer leaves the same account | 57 | 352 ms | 440 ms | 554 ms |

No request failed. The second scenario shows the cost of locking rows: the transfers run one at a time. Each one also adds up every entry of the account since its last daily snapshot, so a busy account gets slower during the day.

The test also showed that the outbox does not keep up: it published about 20 events per second and left 12,145 waiting at the end.

One run of each scenario on a laptop (Ryzen 7 6800HS, 14 GB of usable RAM, Windows 11), with k6, the app, PostgreSQL and Kafka on the same machine. Use the numbers to compare the scenarios, not as the capacity of a server.

To repeat it, start the app as above with `LOGGING_LEVEL_ORG_HIBERNATE_SQL=INFO`, get an `ADMIN` token in `TOKEN` (see [AUTHENTICATION.md](./AUTHENTICATION.md)) and run:

```bash
docker run --rm -v "$PWD/load:/load" --add-host=host.docker.internal:host-gateway grafana/k6 run \
  -e BASE_URL=http://host.docker.internal:8080 -e TOKEN="$TOKEN" -e SCENARIO=spread /load/transfers.js
```

`SCENARIO=one-payer` runs the second one. While the app runs, `/actuator/prometheus` exposes its metrics to an `ADMIN`.

## Known limitations

- **The outbox holds row locks while it waits for Kafka:** a slow broker means a long database transaction.
- **Failed events need manual work:** after 5 failed attempts an event is marked `FAILED`, and nothing sends it again.
- **No key rotation:** account numbers saved with one encryption key cannot be read with another.
- **No load test yet**, so there are no throughput or latency numbers.
