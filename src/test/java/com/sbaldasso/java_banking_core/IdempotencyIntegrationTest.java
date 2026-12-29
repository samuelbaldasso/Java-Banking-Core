package com.sbaldasso.java_banking_core;

import com.jayway.jsonpath.JsonPath;
import com.sbaldasso.java_banking_core.application.service.AccountApplicationService;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Checks what a client receives when it sends the same external ID again,
 * after the first request has finished.
 */
@SpringBootTest(properties = "ledger.outbox.processor.enabled=false")
@Import(PostgresTestConfig.class)
class IdempotencyIntegrationTest {

    @Autowired
    private AccountApplicationService accounts;

    @Autowired
    private WebApplicationContext context;

    private MockMvc mvc;
    private String customer;
    private String funding;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .defaultRequest(get("/").with(user("admin").roles("ADMIN")))
                .apply(springSecurity())
                .build();
        customer = accounts.createAccount(AccountType.ASSET, "BRL").getAccountId().toString();
        funding = accounts.createAccount(AccountType.LIABILITY, "BRL").getAccountId().toString();
    }

    @Test
    void shouldReturnExistingTransactionWhenContentIsTheSame() throws Exception {
        UUID externalId = UUID.randomUUID();
        String debit = entry(customer, "10", "DEBIT");
        String credit = entry(funding, "10", "CREDIT");
        String transactionId = transactionId(postTransaction(externalId, "DEPOSIT", debit, credit));

        // Entry order and trailing zeros do not change the content
        postTransaction(externalId, "DEPOSIT", entry(funding, "10.00", "CREDIT"), debit)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionId").value(transactionId))
                .andExpect(jsonPath("$.replayed").doesNotExist());
    }

    @Test
    void shouldReturnConflictWhenContentIsDifferent() throws Exception {
        UUID externalId = UUID.randomUUID();
        String debit = entry(customer, "10", "DEBIT");
        String credit = entry(funding, "10", "CREDIT");
        postTransaction(externalId, "DEPOSIT", debit, credit).andExpect(status().isCreated());

        String otherAccount = accounts.createAccount(AccountType.ASSET, "BRL").getAccountId().toString();

        // Amount
        postTransaction(externalId, "DEPOSIT", entry(customer, "11", "DEBIT"), entry(funding, "11", "CREDIT"))
                .andExpect(status().isConflict());
        // Account
        postTransaction(externalId, "DEPOSIT", entry(otherAccount, "10", "DEBIT"), credit)
                .andExpect(status().isConflict());
        // Direction
        postTransaction(externalId, "DEPOSIT", entry(customer, "10", "CREDIT"), entry(funding, "10", "DEBIT"))
                .andExpect(status().isConflict());
        // Event type
        postTransaction(externalId, "TRANSFER", debit, credit).andExpect(status().isConflict());
        // Repeated entries
        postTransaction(externalId, "DEPOSIT", debit, debit, credit, credit).andExpect(status().isConflict());
    }

    @Test
    void shouldReturnConflictWhenReversalIdBelongsToAnotherTransaction() throws Exception {
        String first = transactionId(postTransaction(UUID.randomUUID(), "DEPOSIT",
                entry(customer, "10", "DEBIT"), entry(funding, "10", "CREDIT")));
        String second = transactionId(postTransaction(UUID.randomUUID(), "DEPOSIT",
                entry(customer, "20", "DEBIT"), entry(funding, "20", "CREDIT")));
        UUID reversalExternalId = UUID.randomUUID();

        String reversalId = transactionId(reverse(first, reversalExternalId));

        reverse(first, reversalExternalId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionId").value(reversalId));
        reverse(second, reversalExternalId).andExpect(status().isConflict());
    }

    private ResultActions postTransaction(UUID externalId, String eventType, String... entries) throws Exception {
        return mvc.perform(post("/api/v1/transactions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"externalId": "%s", "eventType": "%s", "entries": [%s]}
                        """.formatted(externalId, eventType, String.join(",", entries))));
    }

    private ResultActions reverse(String transactionId, UUID reversalExternalId) throws Exception {
        return mvc.perform(post("/api/v1/transactions/{id}/reverse", transactionId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reversalExternalId\": \"%s\"}".formatted(reversalExternalId)));
    }

    private String entry(String accountId, String amount, String entryType) {
        return """
                {"accountId": "%s", "amount": %s, "currency": "BRL", "entryType": "%s"}
                """.formatted(accountId, amount, entryType);
    }

    private String transactionId(ResultActions response) throws Exception {
        String body = response.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.transactionId");
    }
}
