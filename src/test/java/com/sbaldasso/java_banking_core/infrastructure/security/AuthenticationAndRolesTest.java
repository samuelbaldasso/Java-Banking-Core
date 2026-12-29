package com.sbaldasso.java_banking_core.infrastructure.security;

import com.sbaldasso.java_banking_core.PostgresTestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 401 means the API does not know who is calling; 403 means it knows, and the
 * role is not enough. Only the signature check is faked: the roles go through the
 * real {@link KeycloakJwtConverter}.
 */
@SpringBootTest(properties = "ledger.outbox.processor.enabled=false")
@Import(PostgresTestConfig.class)
class AuthenticationAndRolesTest {

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        for (String role : List.of("ADMIN", "USER", "AUDITOR")) {
            when(jwtDecoder.decode(role)).thenReturn(Jwt.withTokenValue(role)
                    .header("alg", "RS256")
                    .subject("subject-of-" + role)
                    .claim("preferred_username", role.toLowerCase())
                    .claim("realm_access", Map.of("roles", List.of(role)))
                    .build());
        }
        when(jwtDecoder.decode("forged")).thenThrow(new BadJwtException("Invalid signature"));
    }

    @ParameterizedTest
    @CsvSource({
            "GET,  /api/v1/accounts",
            "POST, /api/v1/accounts",
            "GET,  /api/v1/accounts/{id}",
            "POST, /api/v1/accounts/{id}/block",
            "POST, /api/v1/accounts/{id}/unblock",
            "POST, /api/v1/accounts/{id}/close",
            "POST, /api/v1/transactions",
            "GET,  /api/v1/transactions/{id}",
            "POST, /api/v1/transactions/{id}/reverse",
            "GET,  /api/v1/balances/{id}",
            "GET,  /api/v1/balances/{id}/as-of"
    })
    void shouldRequireAValidTokenAndAKnownRole(String method, String url) throws Exception {
        call(method, url, null).andExpect(status().isUnauthorized());
        call(method, url, "forged").andExpect(status().isUnauthorized());
        call(method, url, "AUDITOR").andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @CsvSource({
            "/api/v1/accounts",
            "/api/v1/accounts/{id}/block",
            "/api/v1/accounts/{id}/unblock",
            "/api/v1/accounts/{id}/close"
    })
    void shouldLetOnlyAdminsManageAccounts(String url) throws Exception {
        call("POST", url, "USER").andExpect(status().isForbidden());
        // Past the security filter: the empty body or the unknown account is refused instead
        call("POST", url, "ADMIN").andExpect(status().is(url.endsWith("accounts") ? 400 : 404));
    }

    @ParameterizedTest
    @CsvSource({ "USER", "ADMIN" })
    void shouldLetBothRolesReadBalances(String role) throws Exception {
        // 404, not 403: the role is accepted and the account does not exist
        call("GET", "/api/v1/balances/{id}", role).andExpect(status().isNotFound());
    }

    @Test
    void healthShouldBePublic() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    private ResultActions call(String method, String url, String token) throws Exception {
        MockHttpServletRequestBuilder request = request(HttpMethod.valueOf(method),
                url.replace("{id}", UUID.randomUUID().toString()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(request);
    }
}
