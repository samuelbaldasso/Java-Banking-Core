package com.sbaldasso.java_banking_core.domain.service;

import com.sbaldasso.java_banking_core.domain.model.Account;
import com.sbaldasso.java_banking_core.domain.model.LedgerEntry;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountType;
import com.sbaldasso.java_banking_core.domain.valueobject.Money;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/**
 * Domain service for calculating account balances from ledger entries.
 * 
 * Core Principle: Balance is DERIVED from ledger entries, never stored as
 * source of truth.
 * 
 * Balance Calculation Rules:
 * - ASSET accounts: debits increase, credits decrease
 * - LIABILITY accounts: credits increase, debits decrease
 * - EQUITY accounts: credits increase, debits decrease
 * - REVENUE accounts: credits increase, debits decrease
 * - EXPENSE accounts: debits increase, credits decrease
 * 
 * Only POSTED transactions impact balance.
 */
@Service
public class BalanceCalculator {

    /**
     * Calculates the current balance for an account from its ledger entries.
     * Only includes POSTED transactions.
     * 
     * @param account The account to calculate balance for
     * @param entries All ledger entries for this account (filtered to POSTED only)
     * @return Current balance as Money
     */
    public Money calculateBalance(Account account, List<LedgerEntry> entries) {
        return calculateBalanceAsOf(account, entries, null);
    }

    /**
     * Calculates the balance for an account as of a specific point in time.
     * Only includes POSTED transactions with eventTime <= asOfTime.
     * 
     * @param account  The account to calculate balance for
     * @param entries  All ledger entries for this account (filtered to POSTED only)
     * @param asOfTime Point in time to calculate balance (null = current)
     * @return Balance as of the specified time
     */
    public Money calculateBalanceAsOf(Account account, List<LedgerEntry> entries, Instant asOfTime) {
        List<LedgerEntry> entriesUntilCutoff = entries.stream()
                .filter(entry -> asOfTime == null || !entry.getEventTime().isAfter(asOfTime))
                .toList();

        return applyEntries(Money.zero(account.getCurrencyCode()), entriesUntilCutoff, account.getAccountType());
    }

    /**
     * Applies entries to an opening balance.
     * Adds up all increases before subtracting the decreases, so the result does
     * not depend on entry order: Money cannot be negative, not even halfway.
     * 
     * @param openingBalance Balance before the entries
     * @param entries        Entries to apply, all from the same account
     * @param accountType    Type of the account
     * @return Balance after the entries
     */
    public Money applyEntries(Money openingBalance, List<LedgerEntry> entries, AccountType accountType) {
        Money increases = openingBalance;
        Money decreases = Money.zero(openingBalance.getCurrencyCode());

        for (LedgerEntry entry : entries) {
            if (shouldIncreaseBalance(accountType, entry.isDebit())) {
                increases = increases.add(entry.getAmount());
            } else {
                decreases = decreases.add(entry.getAmount());
            }
        }

        return increases.subtract(decreases);
    }

    /**
     * Determines if an entry should increase the balance based on account type and
     * entry type.
     * 
     * Rules:
     * - ASSET & EXPENSE: debits increase, credits decrease
     * - LIABILITY, EQUITY & REVENUE: credits increase, debits decrease
     */
    private boolean shouldIncreaseBalance(AccountType accountType, boolean isDebit) {
        return switch (accountType) {
            case ASSET, EXPENSE -> isDebit;
            case LIABILITY, EQUITY, REVENUE -> !isDebit;
        };
    }
}
