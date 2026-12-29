package com.sbaldasso.java_banking_core.domain.model;

import com.sbaldasso.java_banking_core.domain.exception.InvalidAccountException;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountStatus;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Account aggregate root.
 * Represents a financial account in the ledger system.
 * 
 * Business Rules:
 * - One account, one currency (multi-currency requires multiple accounts)
 * - Accounts are never deleted, only closed
 * - A closed account has a zero balance, and no transaction can change it
 * - Only ACTIVE accounts can accept new transactions
 * - An account without an owner is internal: only an administrator can use it
 */
public class Account {
    private static final Pattern ACCOUNT_NUMBER = Pattern.compile("[A-Za-z0-9-]{5,34}");

    private final UUID accountId;
    private final AccountType accountType;
    private final Currency currency;
    private AccountStatus status;
    private final Instant createdAt;
    private final String accountNumber; // Sensitive: keep it out of logs and toString
    private final String ownerId;

    // Package-private constructor for reconstitution from repository
    Account(UUID accountId, AccountType accountType, Currency currency,
            AccountStatus status, Instant createdAt, String accountNumber, String ownerId) {
        this.accountId = accountId;
        this.accountType = accountType;
        this.currency = currency;
        this.status = status;
        this.createdAt = createdAt;
        this.accountNumber = accountNumber;
        this.ownerId = ownerId;
    }

    /**
     * Creates a new account (factory method).
     */
    public static Account create(AccountType accountType, String currencyCode) {
        return create(accountType, currencyCode, null, null);
    }

    /**
     * Creates a new account with an optional bank account number and an optional
     * owner.
     * 
     * @throws InvalidAccountException if the account number is malformed
     */
    public static Account create(AccountType accountType, String currencyCode, String accountNumber,
            String ownerId) {
        Objects.requireNonNull(accountType, "Account type cannot be null");
        Objects.requireNonNull(currencyCode, "Currency code cannot be null");
        if (accountNumber != null && !ACCOUNT_NUMBER.matcher(accountNumber).matches()) {
            throw new InvalidAccountException(
                    "Account number must have 5 to 34 letters, digits or hyphens");
        }

        return new Account(
                UUID.randomUUID(),
                accountType,
                Currency.getInstance(currencyCode),
                AccountStatus.ACTIVE,
                Instant.now(),
                accountNumber,
                ownerId);
    }

    /**
     * Reconstitutes an existing account from persistence, preserving its
     * original identity instead of minting a new one.
     */
    public static Account reconstitute(UUID accountId, AccountType accountType, String currencyCode,
            AccountStatus status, Instant createdAt, String accountNumber, String ownerId) {
        Objects.requireNonNull(accountId, "Account ID cannot be null");
        Objects.requireNonNull(accountType, "Account type cannot be null");
        Objects.requireNonNull(currencyCode, "Currency code cannot be null");
        Objects.requireNonNull(status, "Status cannot be null");
        Objects.requireNonNull(createdAt, "Created at cannot be null");

        return new Account(
                accountId,
                accountType,
                Currency.getInstance(currencyCode),
                status,
                createdAt,
                accountNumber,
                ownerId);
    }

    /**
     * Validates if this account can accept a transaction.
     * 
     * @throws InvalidAccountException if account cannot accept transactions
     */
    public void validateCanAcceptTransaction() {
        if (!status.canAcceptTransactions()) {
            throw new InvalidAccountException(
                    String.format("Account %s is %s and cannot accept transactions",
                            accountId, status));
        }
    }

    /**
     * Validates that this account is not closed. Unlike new transactions, a
     * reversal is allowed on a blocked account.
     * 
     * @throws InvalidAccountException if this account is closed
     */
    public void validateNotClosed() {
        if (status == AccountStatus.CLOSED) {
            throw new InvalidAccountException(
                    String.format("Account %s is CLOSED and its transactions cannot be reversed", accountId));
        }
    }

    /**
     * Validates if the given currency matches this account's currency.
     * 
     * @throws InvalidAccountException if currencies don't match
     */
    public void validateCurrency(String currencyCode) {
        if (!this.currency.getCurrencyCode().equals(currencyCode)) {
            throw new InvalidAccountException(
                    String.format("Currency mismatch: account currency is %s, transaction currency is %s",
                            this.currency.getCurrencyCode(), currencyCode));
        }
    }

    /**
     * Blocks this account, preventing new transactions.
     */
    public void block() {
        if (status == AccountStatus.CLOSED) {
            throw new InvalidAccountException("Cannot block a closed account");
        }
        this.status = AccountStatus.BLOCKED;
    }

    /**
     * Unblocks this account, allowing new transactions.
     */
    public void unblock() {
        if (status == AccountStatus.CLOSED) {
            throw new InvalidAccountException("Cannot unblock a closed account");
        }
        this.status = AccountStatus.ACTIVE;
    }

    /**
     * Closes this account permanently.
     * 
     * @param balance Current balance of this account
     * @throws InvalidAccountException if the account still has money, which nobody
     *                                 could move after the close
     */
    public void close(BigDecimal balance) {
        if (balance.signum() != 0) {
            throw new InvalidAccountException(
                    String.format("Account %s cannot be closed with a balance of %s", accountId, balance));
        }
        this.status = AccountStatus.CLOSED;
    }

    // Getters
    public UUID getAccountId() {
        return accountId;
    }

    public AccountType getAccountType() {
        return accountType;
    }

    public Currency getCurrency() {
        return currency;
    }

    public String getCurrencyCode() {
        return currency.getCurrencyCode();
    }

    public AccountStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Optional<String> getAccountNumber() {
        return Optional.ofNullable(accountNumber);
    }

    /**
     * Returns the account number with everything but the last two characters hidden.
     */
    public Optional<String> getMaskedAccountNumber() {
        return getAccountNumber().map(number -> "****" + number.substring(number.length() - 2));
    }

    public Optional<String> getOwnerId() {
        return Optional.ofNullable(ownerId);
    }

    public boolean isActive() {
        return status == AccountStatus.ACTIVE;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (o == null || getClass() != o.getClass())
            return false;
        Account account = (Account) o;
        return accountId.equals(account.accountId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(accountId);
    }

    @Override
    public String toString() {
        return String.format("Account{id=%s, type=%s, currency=%s, status=%s}",
                accountId, accountType, currency.getCurrencyCode(), status);
    }
}
