package com.sbaldasso.java_banking_core;

import com.sbaldasso.java_banking_core.application.service.AccountApplicationService;
import com.sbaldasso.java_banking_core.application.service.LedgerApplicationService;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Missing fields are the client's mistake (400). A NullPointerException
 * anywhere else is a bug in the server (500).
 */
@SpringBootTest(properties = "ledger.outbox.processor.enabled=false")
@Import(PostgresTestConfig.class)
class RequestValidationIntegrationTest {

    @Autowired
    private AccountApplicationService accounts;

    @MockitoSpyBean
    private LedgerApplicationService ledger;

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
    void shouldReturnBadRequestWhenTransactionFieldsAreMissing() throws Exception {
        String entries = "[" + entry(customer, "DEBIT") + "," + entry(funding, "CREDIT") + "]";

        postJson("/api/v1/transactions", "{\"eventType\":\"DEPOSIT\",\"entries\":" + entries + "}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['externalId']").exists());
        postJson("/api/v1/transactions", "{\"externalId\":\"" + UUID.randomUUID() + "\",\"eventType\":\"DEPOSIT\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['entries']").exists());
        postJson("/api/v1/transactions", "{\"externalId\":\"" + UUID.randomUUID() + "\",\"eventType\":\"DEPOSIT\",\"entries\":["
                + "{\"amount\":\"10\",\"currency\":\"BRL\",\"entryType\":\"DEBIT\"}," + entry(funding, "CREDIT") + "]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['entries[0].accountId']").exists());
    }

    @Test
    void shouldReturnBadRequestWhenAccountOrReversalFieldsAreMissing() throws Exception {
        postJson("/api/v1/accounts", "{\"currency\":\"BRL\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['accountType']").exists());
        postJson("/api/v1/transactions/" + UUID.randomUUID() + "/reverse", "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['reversalExternalId']").exists());
    }

    @Test
    void shouldReturnServerErrorWhenServerCodeThrowsNullPointerException() throws Exception {
        doThrow(new NullPointerException("bug")).when(ledger).postTransaction(any());

        String body = "{\"externalId\":\"" + UUID.randomUUID() + "\",\"eventType\":\"DEPOSIT\",\"entries\":["
                + entry(customer, "DEBIT") + "," + entry(funding, "CREDIT") + "]}";
        postJson("/api/v1/transactions", body).andExpect(status().isInternalServerError());
    }

    private org.springframework.test.web.servlet.ResultActions postJson(String url, String body) throws Exception {
        return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String entry(String accountId, String type) {
        return "{\"accountId\":\"" + accountId + "\",\"amount\":\"10\",\"currency\":\"BRL\",\"entryType\":\"" + type + "\"}";
    }
}
