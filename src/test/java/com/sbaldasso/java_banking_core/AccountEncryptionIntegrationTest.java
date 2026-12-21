package com.sbaldasso.java_banking_core;

import com.jayway.jsonpath.JsonPath;
import com.sbaldasso.java_banking_core.application.service.AccountApplicationService;
import com.sbaldasso.java_banking_core.infrastructure.persistence.repository.AccountJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "ledger.outbox.processor.enabled=false")
@Import(PostgresTestConfig.class)
class AccountEncryptionIntegrationTest {

    private static final String NUMBER = "0001-123456";

    @Autowired
    private AccountApplicationService accounts;

    @Autowired
    private AccountJpaRepository accountRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private WebApplicationContext context;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void shouldStoreAccountNumberEncryptedAndReadItBack() throws Exception {
        UUID first = create();
        UUID second = create();

        assertFalse(storedValue(first).contains("123456"), storedValue(first));
        // Random salt: equal numbers cannot be matched by looking at the table
        assertNotEquals(storedValue(first), storedValue(second));
        assertEquals(NUMBER, accountRepository.findById(first).orElseThrow().getAccountNumber());
    }

    @Test
    void shouldKeepAccountNumberWhenStatusChanges() throws Exception {
        UUID accountId = create();

        accounts.blockAccount(accountId);

        assertEquals(NUMBER, accountRepository.findById(accountId).orElseThrow().getAccountNumber());
    }

    @Test
    void shouldReturnOnlyMaskedAccountNumber() throws Exception {
        String body = postAccount(NUMBER)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.maskedAccountNumber").value("****56"))
                .andReturn().getResponse().getContentAsString();

        assertFalse(body.contains(NUMBER), body);
    }

    @Test
    void shouldRejectMalformedAccountNumber() throws Exception {
        postAccount("12").andExpect(status().isBadRequest());
    }

    private UUID create() throws Exception {
        String body = postAccount(NUMBER).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.accountId"));
    }

    private ResultActions postAccount(String accountNumber) throws Exception {
        return mvc.perform(post("/api/v1/accounts")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"accountType": "ASSET", "currency": "BRL", "accountNumber": "%s"}
                        """.formatted(accountNumber)));
    }

    private String storedValue(UUID accountId) {
        return jdbc.queryForObject("SELECT account_number FROM accounts WHERE account_id = ?", String.class,
                accountId);
    }
}
