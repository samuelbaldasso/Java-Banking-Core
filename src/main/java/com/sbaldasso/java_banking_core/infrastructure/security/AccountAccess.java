package com.sbaldasso.java_banking_core.infrastructure.security;

import com.sbaldasso.java_banking_core.application.command.PostTransactionCommand;
import com.sbaldasso.java_banking_core.application.dto.LedgerEntryDto;
import com.sbaldasso.java_banking_core.application.service.LedgerApplicationService;
import com.sbaldasso.java_banking_core.domain.exception.InvalidAccountException;
import com.sbaldasso.java_banking_core.domain.valueobject.EntryType;
import com.sbaldasso.java_banking_core.domain.valueobject.Money;
import com.sbaldasso.java_banking_core.infrastructure.persistence.repository.AccountJpaRepository;
import com.sbaldasso.java_banking_core.infrastructure.persistence.repository.AccountJpaRepository.AccountOwnership;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Decides which accounts the caller can use. Called from {@code @PreAuthorize} in
 * the controllers.
 * 
 * An ADMIN can use every account. A USER can:
 * - read their own accounts, and the transactions that touch them
 * - move money out of their own accounts, into any account
 * 
 * The owner is the "sub" claim of the token, because a username can change.
 */
@Component("accountAccess")
public class AccountAccess {

    private final AccountJpaRepository accountRepository;
    private final LedgerApplicationService ledgerService;

    public AccountAccess(AccountJpaRepository accountRepository, LedgerApplicationService ledgerService) {
        this.accountRepository = accountRepository;
        this.ledgerService = ledgerService;
    }

    public boolean isAdmin() {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        return caller != null && caller.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
    }

    /**
     * Returns the subject of the caller's token.
     * 
     * @throws IllegalStateException if there is none, so that it never matches an
     *                               account without an owner
     */
    public String callerId() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken caller
                && caller.getToken().getSubject() != null) {
            return caller.getToken().getSubject();
        }
        throw new IllegalStateException("The caller has no token subject");
    }

    public boolean canRead(UUID accountId) {
        return isAdmin() || isOwn(findAccounts(List.of(accountId)).get(accountId));
    }

    public boolean canReadTransaction(UUID transactionId) {
        return isAdmin() || findAccounts(ledgerService.getTransaction(transactionId).getEntries().stream()
                .map(LedgerEntryDto::getAccountId)
                .collect(Collectors.toSet()))
                .values().stream().anyMatch(this::isOwn);
    }

    public boolean canPost(PostTransactionCommand command) {
        return isAdmin() || movesOnlyOwnMoney(command.getEntries().stream()
                .map(entry -> new Movement(entry.getAccountId(), entry.getEntryType(),
                        Money.of(entry.getAmount(), entry.getCurrency())))
                .toList());
    }

    /**
     * A reversal takes the money back from whoever received it, so only they can ask
     * for it.
     */
    public boolean canReverse(UUID transactionId) {
        return isAdmin() || movesOnlyOwnMoney(ledgerService.getTransaction(transactionId).getEntries().stream()
                .map(entry -> new Movement(entry.getAccountId(),
                        entry.getEntryType() == EntryType.DEBIT ? EntryType.CREDIT : EntryType.DEBIT,
                        Money.of(entry.getAmount(), entry.getCurrency())))
                .toList());
    }

    private record Movement(UUID accountId, EntryType entryType, Money amount) {
    }

    /**
     * Checks that every balance that goes down belongs to the caller, and that the
     * other balances go up by the same amount.
     * 
     * The second rule matters because a balanced transaction can still create money
     * for a customer: a deposit debits an ASSET and credits a LIABILITY, and both
     * balances go up. Only an ADMIN can do that.
     */
    private boolean movesOnlyOwnMoney(List<Movement> movements) {
        Map<UUID, AccountOwnership> accounts = findAccounts(movements.stream()
                .map(Movement::accountId)
                .collect(Collectors.toSet()));
        Map<String, BigDecimal> netByCurrency = new HashMap<>();

        for (Movement movement : movements) {
            AccountOwnership account = accounts.get(movement.accountId());
            boolean increases = movement.entryType() == EntryType.DEBIT
                    ? account.getAccountType().isDebitIncrease()
                    : account.getAccountType().isCreditIncrease();
            if (!increases && !isOwn(account)) {
                return false;
            }
            BigDecimal amount = movement.amount().getAmount();
            netByCurrency.merge(movement.amount().getCurrencyCode(),
                    increases ? amount : amount.negate(), BigDecimal::add);
        }
        return netByCurrency.values().stream().allMatch(net -> net.signum() == 0);
    }

    private boolean isOwn(AccountOwnership account) {
        return callerId().equals(account.getOwnerId());
    }

    private Map<UUID, AccountOwnership> findAccounts(Collection<UUID> accountIds) {
        Map<UUID, AccountOwnership> accounts = accountRepository.findOwnership(accountIds).stream()
                .collect(Collectors.toMap(AccountOwnership::getAccountId, Function.identity()));
        for (UUID accountId : accountIds) {
            if (!accounts.containsKey(accountId)) {
                throw new InvalidAccountException("Account not found: " + accountId);
            }
        }
        return accounts;
    }
}
