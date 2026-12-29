package com.sbaldasso.java_banking_core;

import com.sbaldasso.java_banking_core.application.command.EntryCommand;
import com.sbaldasso.java_banking_core.application.command.PostTransactionCommand;
import com.sbaldasso.java_banking_core.application.service.AccountApplicationService;
import com.sbaldasso.java_banking_core.application.service.BalanceApplicationService;
import com.sbaldasso.java_banking_core.application.service.LedgerApplicationService;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountType;
import com.sbaldasso.java_banking_core.domain.valueobject.EntryType;
import com.sbaldasso.java_banking_core.domain.valueobject.EventType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A USER can only read their own accounts and only move their own money. Alice
 * and Bob start with 100 each.
 */
@SpringBootTest(properties = "ledger.outbox.processor.enabled=false")
@Import(PostgresTestConfig.class)
class AccountOwnershipIntegrationTest {

    @Autowired
    private AccountApplicationService accounts;

    @Autowired
    private LedgerApplicationService ledger;

    @Autowired
    private BalanceApplicationService balances;

    @Autowired
    private WebApplicationContext context;

    private MockMvc mvc;
    private String alice;
    private String bob;
    private UUID aliceAccount;
    private UUID bobAccount;
    private UUID funding;
    private UUID bobDeposit;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        alice = "alice-" + UUID.randomUUID();
        bob = "bob-" + UUID.randomUUID();
        aliceAccount = account(AccountType.ASSET, alice);
        bobAccount = account(AccountType.ASSET, bob);
        funding = account(AccountType.LIABILITY, null);
        deposit(aliceAccount);
        bobDeposit = deposit(bobAccount);
    }

    @Test
    void userShouldReadOnlyTheirOwnAccounts() throws Exception {
        for (String url : List.of("/api/v1/accounts/%s", "/api/v1/balances/%s",
                "/api/v1/balances/%s/as-of?time=2030-01-01T00:00:00Z")) {
            call(get(url.formatted(aliceAccount)), user(alice)).andExpect(status().isOk());
            call(get(url.formatted(bobAccount)), user(alice)).andExpect(status().isForbidden());
            call(get(url.formatted(funding)), user(alice)).andExpect(status().isForbidden());
            call(get(url.formatted(bobAccount)), admin()).andExpect(status().isOk());
        }
    }

    @Test
    void listShouldShowUsersOnlyTheirOwnAccounts() throws Exception {
        call(get("/api/v1/accounts"), user(alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].accountId").value(aliceAccount.toString()));
    }

    @Test
    void userShouldReadOnlyTransactionsThatTouchTheirAccounts() throws Exception {
        call(get("/api/v1/transactions/" + bobDeposit), user(bob)).andExpect(status().isOk());
        call(get("/api/v1/transactions/" + bobDeposit), user(alice)).andExpect(status().isForbidden());
    }

    @Test
    void userShouldSendTheirOwnMoneyToSomeoneElse() throws Exception {
        transfer(bobAccount, aliceAccount, user(alice)).andExpect(status().isCreated());

        assertBalances("90.00", "110.00");
    }

    @Test
    void userShouldNotTakeMoneyFromSomeoneElse() throws Exception {
        transfer(aliceAccount, bobAccount, user(alice)).andExpect(status().isForbidden());

        assertBalances("100.00", "100.00");
    }

    @Test
    void userShouldNotCreateMoneyWithADeposit() throws Exception {
        // Balanced, and no balance goes down: only the "same amount" rule refuses it
        transfer(aliceAccount, funding, user(alice)).andExpect(status().isForbidden());

        assertBalances("100.00", "100.00");
    }

    @Test
    void userShouldNotHideATheftInALargerTransaction() throws Exception {
        String body = """
                {"externalId": "%s", "eventType": "TRANSFER", "entries": [
                  {"accountId": "%s", "amount": 1, "currency": "BRL", "entryType": "CREDIT"},
                  {"accountId": "%s", "amount": 9, "currency": "BRL", "entryType": "CREDIT"},
                  {"accountId": "%s", "amount": 10, "currency": "BRL", "entryType": "DEBIT"}]}
                """.formatted(UUID.randomUUID(), aliceAccount, bobAccount, aliceAccount);

        call(post("/api/v1/transactions").contentType(MediaType.APPLICATION_JSON).content(body), user(alice))
                .andExpect(status().isForbidden());
        assertBalances("100.00", "100.00");
    }

    @Test
    void onlyTheReceiverShouldReverseATransfer() throws Exception {
        UUID payment = ledger.postTransaction(command(bobAccount, aliceAccount, "10")).getTransactionId();

        reverse(payment, user(alice)).andExpect(status().isForbidden());
        assertBalances("90.00", "110.00");

        reverse(payment, user(bob)).andExpect(status().isCreated());
        assertBalances("100.00", "100.00");
    }

    @Test
    void adminShouldCreateAccountForAnOwner() throws Exception {
        String carol = "carol-" + UUID.randomUUID();
        call(post("/api/v1/accounts").contentType(MediaType.APPLICATION_JSON)
                .content("{\"accountType\": \"ASSET\", \"currency\": \"BRL\", \"ownerId\": \"%s\"}".formatted(carol)),
                admin())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ownerId").value(carol));

        call(get("/api/v1/accounts"), user(carol)).andExpect(jsonPath("$.content.length()").value(1));
    }

    private UUID account(AccountType type, String ownerId) {
        return accounts.createAccount(type, "BRL", null, ownerId).getAccountId();
    }

    private UUID deposit(UUID account) {
        return ledger.postTransaction(command(account, funding, "100")).getTransactionId();
    }

    private static PostTransactionCommand command(UUID debit, UUID credit, String amount) {
        return new PostTransactionCommand(UUID.randomUUID(), EventType.TRANSFER, List.of(
                new EntryCommand(debit, new BigDecimal(amount), "BRL", EntryType.DEBIT),
                new EntryCommand(credit, new BigDecimal(amount), "BRL", EntryType.CREDIT)));
    }

    /** Moves 10 from the credited to the debited account: both are ASSET accounts. */
    private ResultActions transfer(UUID debit, UUID credit, RequestPostProcessor caller) throws Exception {
        String body = """
                {"externalId": "%s", "eventType": "TRANSFER", "entries": [
                  {"accountId": "%s", "amount": 10, "currency": "BRL", "entryType": "DEBIT"},
                  {"accountId": "%s", "amount": 10, "currency": "BRL", "entryType": "CREDIT"}]}
                """.formatted(UUID.randomUUID(), debit, credit);
        return call(post("/api/v1/transactions").contentType(MediaType.APPLICATION_JSON).content(body), caller);
    }

    private ResultActions reverse(UUID transactionId, RequestPostProcessor caller) throws Exception {
        return call(post("/api/v1/transactions/{id}/reverse", transactionId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reversalExternalId\": \"%s\"}".formatted(UUID.randomUUID())), caller);
    }

    private ResultActions call(MockHttpServletRequestBuilder request, RequestPostProcessor caller) throws Exception {
        return mvc.perform(request.with(caller));
    }

    private void assertBalances(String expectedAlice, String expectedBob) {
        assertEquals(new BigDecimal(expectedAlice), balances.getBalance(aliceAccount).getBalance());
        assertEquals(new BigDecimal(expectedBob), balances.getBalance(bobAccount).getBalance());
    }

    private static RequestPostProcessor user(String subject) {
        return jwt().jwt(token -> token.subject(subject)).authorities(new SimpleGrantedAuthority("ROLE_USER"));
    }

    private static RequestPostProcessor admin() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }
}
