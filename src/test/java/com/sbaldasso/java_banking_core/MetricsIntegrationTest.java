package com.sbaldasso.java_banking_core;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "ledger.outbox.processor.enabled=false",
        // Spring Boot turns metrics exporters off in tests
        "management.prometheus.metrics.export.enabled=true"
})
@Import(PostgresTestConfig.class)
class MetricsIntegrationTest {

    @Autowired
    private WebApplicationContext context;

    @Test
    void shouldShowMetricsOnlyToAdmins() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

        mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/prometheus").with(user("test_user").roles("USER")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/actuator/prometheus").with(user("admin_user").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("hikaricp_connections_active")));
    }
}
