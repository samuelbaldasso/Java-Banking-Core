package com.sbaldasso.java_banking_core.infrastructure.config;

import com.sbaldasso.java_banking_core.domain.service.BalanceCalculator;
import com.sbaldasso.java_banking_core.domain.service.DoubleEntryValidator;
import com.sbaldasso.java_banking_core.domain.service.TransactionProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the domain services as beans, so the domain layer itself does not
 * depend on Spring.
 */
@Configuration
public class DomainConfig {

    @Bean
    public BalanceCalculator balanceCalculator() {
        return new BalanceCalculator();
    }

    @Bean
    public DoubleEntryValidator doubleEntryValidator() {
        return new DoubleEntryValidator();
    }

    @Bean
    public TransactionProcessor transactionProcessor(DoubleEntryValidator validator) {
        return new TransactionProcessor(validator);
    }
}
