package com.sbaldasso.java_banking_core;

import com.sbaldasso.java_banking_core.application.command.EntryCommand;
import com.sbaldasso.java_banking_core.application.command.PostTransactionCommand;
import com.sbaldasso.java_banking_core.application.service.AccountApplicationService;
import com.sbaldasso.java_banking_core.application.service.BalanceApplicationService;
import com.sbaldasso.java_banking_core.application.service.LedgerApplicationService;
import com.sbaldasso.java_banking_core.application.service.SnapshotApplicationService;
import com.sbaldasso.java_banking_core.domain.exception.InvalidAccountException;
import com.sbaldasso.java_banking_core.domain.exception.InvalidTransactionException;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountStatus;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountType;
import com.sbaldasso.java_banking_core.domain.valueobject.EntryType;
import com.sbaldasso.java_banking_core.domain.valueobject.EventType;
import com.sbaldasso.java_banking_core.domain.valueobject.TransactionStatus;
import com.sbaldasso.java_banking_core.infrastructure.persistence.repository.LedgerTransactionJpaRepository;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Not @Transactional on purpose: each request must commit in its own
 * transaction, otherwise there is no race to observe.
 */
@SpringBootTest(properties = "ledger.outbox.processor.enabled=false")
@Import(PostgresTestConfig.class)
class LedgerConcurrencyTest {

    @Autowired
    private AccountApplicationService accounts;

    @Autowired
    private LedgerApplicationService ledger;

    @Autowired
    private BalanceApplicationService balances;

    @Autowired
    private SnapshotApplicationService snapshots;

    @Autowired
    private LedgerTransactionJpaRepository transactions;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private WebApplicationContext context;

    @RepeatedTest(10)
    void shouldReverseOnlyOnceWhenTwoRequestsArriveTogether() throws Exception {
        UUID funding = account(AccountType.LIABILITY);
        UUID customer = account(AccountType.ASSET);
        UUID tx = ledger.postTransaction(transfer(UUID.randomUUID(), customer, funding, "10")).getTransactionId();

        List<Object> results = runTogether(
                () -> ledger.reverseTransaction(tx, UUID.randomUUID()),
                () -> ledger.reverseTransaction(tx, UUID.randomUUID()));

        assertEquals(1, results.stream().filter(InvalidTransactionException.class::isInstance).count(),
                results.toString());
        assertEquals(new BigDecimal("0.00"), balances.getBalance(customer).getBalance());
    }

    @RepeatedTest(10)
    void shouldReturnSameTransactionWhenRequestIsDuplicated() throws Exception {
        UUID funding = account(AccountType.LIABILITY);
        UUID customer = account(AccountType.ASSET);
        UUID externalId = UUID.randomUUID();

        List<Object> results = runTogether(
                () -> ledger.postTransaction(transfer(externalId, customer, funding, "10")).getTransactionId(),
                () -> ledger.postTransaction(transfer(externalId, customer, funding, "10")).getTransactionId());

        assertEquals(results.get(0), results.get(1));
        assertEquals(new BigDecimal("10.00"), balances.getBalance(customer).getBalance());
    }

    @ParameterizedTest
    @ValueSource(strings = { "block", "unblock" })
    void shouldKeepAccountClosedWhenItsStatusChangesDuringTheClose(String change) throws Exception {
        UUID account = account(AccountType.ASSET);

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> statusChange = transactionTemplate.execute(status -> {
                accounts.closeAccount(account);
                transactions.flush();
                Future<?> pending = pool.submit(() -> change.equals("block")
                        ? accounts.blockAccount(account)
                        : accounts.unblockAccount(account));
                awaitBlockedOrDone(pending);
                return pending;
            });

            ExecutionException refused = assertThrows(ExecutionException.class, statusChange::get);
            assertInstanceOf(InvalidAccountException.class, refused.getCause());
        }
        assertEquals(AccountStatus.CLOSED, accounts.getAccount(account).getStatus());
    }

    @Test
    void shouldRejectTransferWithoutFunds() {
        UUID a = account(AccountType.ASSET);
        UUID b = account(AccountType.ASSET);

        assertThrows(InvalidTransactionException.class,
                () -> ledger.postTransaction(transfer(UUID.randomUUID(), b, a, "50")));
        assertEquals(new BigDecimal("0.00"), balances.getBalance(a).getBalance());
    }

    @Test
    void shouldRejectReversalWhenMoneyWasAlreadySpent() {
        UUID funding = account(AccountType.LIABILITY);
        UUID customer = account(AccountType.ASSET);
        UUID shop = account(AccountType.ASSET);
        UUID deposit = ledger.postTransaction(transfer(UUID.randomUUID(), customer, funding, "30"))
                .getTransactionId();
        ledger.postTransaction(transfer(UUID.randomUUID(), shop, customer, "30"));

        assertThrows(InvalidTransactionException.class,
                () -> ledger.reverseTransaction(deposit, UUID.randomUUID()));

        assertEquals(TransactionStatus.POSTED, ledger.getTransaction(deposit).getStatus());
        assertEquals(new BigDecimal("0.00"), balances.getBalance(customer).getBalance());
        assertEquals(new BigDecimal("30.00"), balances.getBalance(funding).getBalance());
    }

    @Test
    void shouldIncludeTransactionThatCommitsWhileSnapshotIsTaken() throws Exception {
        UUID funding = account(AccountType.LIABILITY);
        UUID customer = account(AccountType.ASSET);

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> snapshot = transactionTemplate.execute(status -> {
                ledger.postTransaction(transfer(UUID.randomUUID(), customer, funding, "10"));
                transactions.flush();
                Future<?> pending = pool.submit(() -> snapshots.createCurrentSnapshotForAccount(customer));
                awaitBlockedOrDone(pending);
                return pending;
            });
            snapshot.get();
        }

        assertEquals(new BigDecimal("10.00"), balances.getBalance(customer).getBalance());
    }

    @Test
    void shouldRefuseToCloseAccountThatReceivesMoneyDuringTheClose() throws Exception {
        UUID funding = account(AccountType.LIABILITY);
        UUID customer = account(AccountType.ASSET);

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> close = transactionTemplate.execute(status -> {
                ledger.postTransaction(transfer(UUID.randomUUID(), customer, funding, "10"));
                transactions.flush();
                Future<?> pending = pool.submit(() -> accounts.closeAccount(customer));
                awaitBlockedOrDone(pending);
                return pending;
            });

            ExecutionException refused = assertThrows(ExecutionException.class, close::get);
            assertInstanceOf(InvalidAccountException.class, refused.getCause());
        }
        assertEquals(AccountStatus.ACTIVE, accounts.getAccount(customer).getStatus());
    }

    @Test
    void shouldCloseAccountOnlyAfterItIsEmpty() {
        UUID funding = account(AccountType.LIABILITY);
        UUID customer = account(AccountType.ASSET);
        ledger.postTransaction(transfer(UUID.randomUUID(), customer, funding, "10"));

        assertThrows(InvalidAccountException.class, () -> accounts.closeAccount(customer));
        assertEquals(AccountStatus.ACTIVE, accounts.getAccount(customer).getStatus());

        ledger.postTransaction(transfer(UUID.randomUUID(), funding, customer, "10"));
        assertEquals(AccountStatus.CLOSED, accounts.closeAccount(customer).getStatus());
    }

    @Test
    void shouldRefuseReversalThatPutsMoneyInClosedAccount() {
        UUID funding = account(AccountType.LIABILITY);
        UUID customer = account(AccountType.ASSET);
        UUID shop = account(AccountType.ASSET);
        ledger.postTransaction(transfer(UUID.randomUUID(), customer, funding, "10"));
        UUID purchase = ledger.postTransaction(transfer(UUID.randomUUID(), shop, customer, "10")).getTransactionId();
        accounts.closeAccount(customer);

        assertThrows(InvalidAccountException.class, () -> ledger.reverseTransaction(purchase, UUID.randomUUID()));
        assertEquals(new BigDecimal("0.00"), balances.getBalance(customer).getBalance());
    }

    @Test
    void shouldReturnConflictWhenExternalIdIsReusedWithOtherAccounts() throws Exception {
        UUID externalId = UUID.randomUUID();
        UUID funding = account(AccountType.LIABILITY);
        UUID customer = account(AccountType.ASSET);
        String otherRequest = """
                {"externalId": "%s", "eventType": "DEPOSIT", "entries": [
                  {"accountId": "%s", "amount": 10, "currency": "BRL", "entryType": "DEBIT"},
                  {"accountId": "%s", "amount": 10, "currency": "BRL", "entryType": "CREDIT"}]}
                """.formatted(externalId, account(AccountType.ASSET), account(AccountType.LIABILITY));
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
                .defaultRequest(get("/").with(user("admin").roles("ADMIN")))
                .apply(springSecurity())
                .build();

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Integer> response = transactionTemplate.execute(status -> {
                ledger.postTransaction(transfer(externalId, customer, funding, "10"));
                transactions.flush();
                Future<Integer> pending = pool.submit(() -> mvc.perform(post("/api/v1/transactions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(otherRequest)).andReturn().getResponse().getStatus());
                awaitBlockedOrDone(pending);
                return pending;
            });
            assertEquals(409, response.get());
        }
    }

    /** Waits until the task finishes or PostgreSQL reports a session waiting for a lock. */
    private void awaitBlockedOrDone(Future<?> task) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!task.isDone()
                && jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Long.class) == 0) {
            assertTrue(System.nanoTime() < deadline, "Task neither finished nor blocked");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
    }

    private UUID account(AccountType type) {
        return accounts.createAccount(type, "BRL").getAccountId();
    }

    private PostTransactionCommand transfer(UUID externalId, UUID debit, UUID credit, String amount) {
        return new PostTransactionCommand(externalId, EventType.TRANSFER, List.of(
                new EntryCommand(debit, new BigDecimal(amount), "BRL", EntryType.DEBIT),
                new EntryCommand(credit, new BigDecimal(amount), "BRL", EntryType.CREDIT)));
    }

    /** Releases both tasks at the same instant and returns each result, or the exception it threw. */
    private List<Object> runTogether(Callable<?> first, Callable<?> second) throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<?> task : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        return task.call();
                    } catch (Exception e) {
                        return e;
                    }
                }));
            }
            return List.of(futures.get(0).get(), futures.get(1).get());
        }
    }
}
