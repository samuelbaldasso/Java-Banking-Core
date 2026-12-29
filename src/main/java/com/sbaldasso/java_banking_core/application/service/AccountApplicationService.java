package com.sbaldasso.java_banking_core.application.service;

import com.sbaldasso.java_banking_core.application.dto.AccountDto;
import com.sbaldasso.java_banking_core.domain.exception.InvalidAccountException;
import com.sbaldasso.java_banking_core.domain.model.Account;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountType;
import com.sbaldasso.java_banking_core.infrastructure.persistence.entity.AccountJpaEntity;
import com.sbaldasso.java_banking_core.infrastructure.persistence.mapper.AccountMapper;
import com.sbaldasso.java_banking_core.infrastructure.persistence.repository.AccountJpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Application service for account operations.
 * Orchestrates account creation and management.
 *
 * Status changes lock the account row first. Without the lock, two concurrent
 * changes read the same status and the last one to commit wins, so a block
 * could overwrite CLOSED.
 */
@Service
@Transactional
public class AccountApplicationService {

    private final AccountJpaRepository accountRepository;
    private final AccountMapper accountMapper;
    private final BalanceApplicationService balanceService;

    public AccountApplicationService(AccountJpaRepository accountRepository,
            AccountMapper accountMapper,
            BalanceApplicationService balanceService) {
        this.accountRepository = accountRepository;
        this.accountMapper = accountMapper;
        this.balanceService = balanceService;
    }

    /**
     * Creates a new account.
     */
    public AccountDto createAccount(AccountType accountType, String currency) {
        return createAccount(accountType, currency, null, null);
    }

    /**
     * Creates a new account with an optional account number, which is encrypted in
     * the database, and an optional owner, identified by the subject of their token.
     */
    public AccountDto createAccount(AccountType accountType, String currency, String accountNumber,
            String ownerId) {
        Account account = Account.create(accountType, currency, accountNumber, ownerId);

        AccountJpaEntity entity = accountMapper.toEntity(account);
        accountRepository.save(entity);

        return toDto(account);
    }

    /**
     * Retrieves an account by ID.
     */
    @Transactional(readOnly = true)
    public AccountDto getAccount(UUID accountId) {
        AccountJpaEntity entity = accountRepository.findById(accountId)
                .orElseThrow(() -> new InvalidAccountException("Account not found: " + accountId));

        Account account = accountMapper.toDomain(entity);
        return toDto(account);
    }

    /**
     * Lists all accounts with pagination.
     * 
     * @param pageable Pagination parameters (page, size, sort)
     * @return Page of account DTOs
     */
    @Transactional(readOnly = true)
    public Page<AccountDto> listAccounts(Pageable pageable) {
        return accountRepository.findAll(pageable)
                .map(accountMapper::toDomain)
                .map(this::toDto);
    }

    /**
     * Lists the accounts of one owner with pagination.
     */
    @Transactional(readOnly = true)
    public Page<AccountDto> listAccountsOwnedBy(String ownerId, Pageable pageable) {
        return accountRepository.findByOwnerId(ownerId, pageable)
                .map(accountMapper::toDomain)
                .map(this::toDto);
    }

    /**
     * Blocks an account.
     */
    public AccountDto blockAccount(UUID accountId) {
        AccountJpaEntity entity = accountRepository.findByIdWithLock(accountId)
                .orElseThrow(() -> new InvalidAccountException("Account not found: " + accountId));

        Account account = accountMapper.toDomain(entity);
        account.block();

        entity.setStatus(account.getStatus());
        accountRepository.save(entity);

        return toDto(account);
    }

    /**
     * Unblocks an account.
     */
    public AccountDto unblockAccount(UUID accountId) {
        AccountJpaEntity entity = accountRepository.findByIdWithLock(accountId)
                .orElseThrow(() -> new InvalidAccountException("Account not found: " + accountId));

        Account account = accountMapper.toDomain(entity);
        account.unblock();

        entity.setStatus(account.getStatus());
        accountRepository.save(entity);

        return toDto(account);
    }

    /**
     * Closes an account, which must have a zero balance.
     * The lock keeps money from arriving between the balance check and the close.
     */
    public AccountDto closeAccount(UUID accountId) {
        AccountJpaEntity entity = accountRepository.findByIdWithLock(accountId)
                .orElseThrow(() -> new InvalidAccountException("Account not found: " + accountId));

        Account account = accountMapper.toDomain(entity);
        account.close(balanceService.getBalance(accountId).getBalance());

        entity.setStatus(account.getStatus());
        accountRepository.save(entity);

        return toDto(account);
    }

    /**
     * Converts Account domain model to DTO.
     */
    private AccountDto toDto(Account account) {
        return new AccountDto(
                account.getAccountId(),
                account.getAccountType(),
                account.getCurrencyCode(),
                account.getStatus(),
                account.getCreatedAt(),
                account.getMaskedAccountNumber().orElse(null),
                account.getOwnerId().orElse(null));
    }
}
