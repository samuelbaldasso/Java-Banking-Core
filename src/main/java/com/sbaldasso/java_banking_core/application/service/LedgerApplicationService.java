package com.sbaldasso.java_banking_core.application.service;

import com.sbaldasso.java_banking_core.application.command.EntryCommand;
import com.sbaldasso.java_banking_core.application.command.PostTransactionCommand;
import com.sbaldasso.java_banking_core.application.dto.LedgerEntryDto;
import com.sbaldasso.java_banking_core.application.dto.TransactionDto;
import com.sbaldasso.java_banking_core.domain.exception.DuplicateExternalIdException;
import com.sbaldasso.java_banking_core.domain.exception.InvalidAccountException;
import com.sbaldasso.java_banking_core.domain.exception.InvalidTransactionException;
import com.sbaldasso.java_banking_core.domain.model.Account;
import com.sbaldasso.java_banking_core.domain.model.LedgerEntry;
import com.sbaldasso.java_banking_core.domain.model.LedgerTransaction;
import com.sbaldasso.java_banking_core.domain.service.TransactionProcessor;
import com.sbaldasso.java_banking_core.domain.valueobject.EntryType;
import com.sbaldasso.java_banking_core.domain.valueobject.Money;
import com.sbaldasso.java_banking_core.infrastructure.persistence.entity.AccountJpaEntity;
import com.sbaldasso.java_banking_core.infrastructure.persistence.entity.LedgerTransactionJpaEntity;
import com.sbaldasso.java_banking_core.infrastructure.persistence.mapper.AccountMapper;
import com.sbaldasso.java_banking_core.infrastructure.persistence.mapper.LedgerTransactionMapper;
import com.sbaldasso.java_banking_core.infrastructure.persistence.repository.AccountJpaRepository;
import com.sbaldasso.java_banking_core.infrastructure.persistence.repository.LedgerTransactionJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Application service for ledger operations.
 * Orchestrates transaction posting, reversal, and queries with idempotency.
 */
@Service
@Transactional
public class LedgerApplicationService {

        private static final Logger logger = LoggerFactory.getLogger(LedgerApplicationService.class);

        private final AccountJpaRepository accountRepository;
        private final LedgerTransactionJpaRepository transactionRepository;
        private final TransactionProcessor transactionProcessor;
        private final OutboxService outboxService;
        private final BalanceApplicationService balanceService;
        private final AccountMapper accountMapper;
        private final LedgerTransactionMapper transactionMapper;

        public LedgerApplicationService(
                        AccountJpaRepository accountRepository,
                        LedgerTransactionJpaRepository transactionRepository,
                        TransactionProcessor transactionProcessor,
                        OutboxService outboxService,
                        BalanceApplicationService balanceService,
                        AccountMapper accountMapper,
                        LedgerTransactionMapper transactionMapper) {
                this.accountRepository = accountRepository;
                this.transactionRepository = transactionRepository;
                this.transactionProcessor = transactionProcessor;
                this.outboxService = outboxService;
                this.balanceService = balanceService;
                this.accountMapper = accountMapper;
                this.transactionMapper = transactionMapper;
        }

        /**
         * Posts a transaction to the ledger.
         * Implements idempotency via externalId - a retry with the same content returns
         * the existing transaction, and different content is refused.
         */
        public TransactionDto postTransaction(PostTransactionCommand command) {
                // Check for idempotency - if transaction with this externalId already exists,
                // return it
                Optional<LedgerTransactionJpaEntity> existingEntity = transactionRepository
                                .findByExternalId(command.getExternalId());

                if (existingEntity.isPresent()) {
                        logger.info("Transaction with externalId {} already exists, returning existing transaction",
                                        command.getExternalId());
                        LedgerTransaction existing = transactionMapper.toDomain(existingEntity.get());
                        return toDtoIfSameContent(existing, command);
                }

                // Load and lock all affected accounts
                Map<UUID, Account> accounts = lockAccounts(command.getEntries().stream()
                                .map(EntryCommand::getAccountId)
                                .toList());

                // Re-check after the lock: a duplicate request may have committed while we
                // waited
                existingEntity = transactionRepository.findByExternalId(command.getExternalId());
                if (existingEntity.isPresent()) {
                        logger.info("Transaction with externalId {} was posted by a concurrent request, returning it",
                                        command.getExternalId());
                        return toDtoIfSameContent(transactionMapper.toDomain(existingEntity.get()), command);
                }

                // Validate all accounts can accept transactions and currency matches
                validateAccounts(command, accounts);

                // Create ledger entries
                List<LedgerEntry> entries = createEntries(command, accounts);

                // Accounts are locked, so the balance cannot change before we commit
                validateFunds(accounts, entries);

                // Create and validate transaction
                LedgerTransaction transaction = LedgerTransaction.create(
                                command.getExternalId(),
                                command.getEventType(),
                                entries);

                // Post the transaction (validates and changes status to POSTED)
                transactionProcessor.postTransaction(transaction);

                // Persist the transaction
                LedgerTransactionJpaEntity entity = transactionMapper.toEntity(transaction);
                transactionRepository.save(entity);

                logger.info("Posted transaction {} with externalId {}",
                                transaction.getTransactionId(), command.getExternalId());

                // Save event to outbox (in same transaction - guaranteed delivery)
                outboxService.saveTransactionPostedEvent(transaction);

                return toDto(transaction);
        }

        /**
         * Reverses a posted transaction.
         * Creates a mirror transaction with opposite entry types.
         */
        public TransactionDto reverseTransaction(UUID transactionId, UUID reversalExternalId) {
                // Lock the original transaction: a concurrent reversal waits here and then
                // sees the REVERSED status
                LedgerTransactionJpaEntity originalEntity = transactionRepository.findByIdForUpdate(transactionId)
                                .orElseThrow(() -> new InvalidTransactionException(
                                                "Transaction not found: " + transactionId));

                LedgerTransaction originalTransaction = transactionMapper.toDomain(originalEntity);

                // Check for idempotency of reversal
                Optional<LedgerTransactionJpaEntity> existingReversalEntity = transactionRepository
                                .findByExternalId(reversalExternalId);

                if (existingReversalEntity.isPresent()) {
                        logger.info("Reversal with externalId {} already exists, returning existing reversal",
                                        reversalExternalId);
                        LedgerTransaction existingReversal = transactionMapper.toDomain(existingReversalEntity.get());
                        boolean reversesThisTransaction = originalTransaction.getReversalTransactionId()
                                        .filter(existingReversal.getTransactionId()::equals)
                                        .isPresent();
                        if (!reversesThisTransaction) {
                                throw new DuplicateExternalIdException(reversalExternalId);
                        }
                        return toReplayedDto(existingReversal);
                }

                // Lock before creating the entries: their event time must be set while the
                // accounts are locked, or a concurrent snapshot could miss them
                Map<UUID, Account> accounts = lockAccounts(originalTransaction.getEntries().stream()
                                .map(LedgerEntry::getAccountId)
                                .toList());

                // A reversal would leave money in a closed account
                accounts.values().forEach(Account::validateNotClosed);

                // Create reversal transaction
                LedgerTransaction reversalTransaction = transactionProcessor.createReversal(
                                originalTransaction,
                                reversalExternalId);

                // The account that received the money may have spent it already
                validateFunds(accounts, reversalTransaction.getEntries());

                // Post the reversal
                transactionProcessor.executeReversal(originalTransaction, reversalTransaction);

                // Update original transaction status
                originalEntity.setStatus(originalTransaction.getStatus());
                originalEntity.setReversalTransactionId(reversalTransaction.getTransactionId());
                transactionRepository.save(originalEntity);

                // Persist reversal transaction
                LedgerTransactionJpaEntity reversalEntity = transactionMapper.toEntity(reversalTransaction);
                transactionRepository.save(reversalEntity);

                logger.info("Reversed transaction {} with reversal transaction {}",
                                transactionId, reversalTransaction.getTransactionId());

                // Save event to outbox (in same transaction - guaranteed delivery)
                outboxService.saveTransactionReversedEvent(
                                reversalTransaction.getTransactionId(),
                                transactionId);

                return toDto(reversalTransaction);
        }

        /**
         * Retrieves a transaction by ID.
         */
        @Transactional(readOnly = true)
        public TransactionDto getTransaction(UUID transactionId) {
                LedgerTransactionJpaEntity entity = transactionRepository.findByIdWithEntries(transactionId)
                                .orElseThrow(() -> new InvalidTransactionException(
                                                "Transaction not found: " + transactionId));

                LedgerTransaction transaction = transactionMapper.toDomain(entity);
                return toDto(transaction);
        }

        /**
         * Returns the existing transaction if the command is a retry of it.
         * 
         * @throws DuplicateExternalIdException if the command has different content
         */
        private TransactionDto toDtoIfSameContent(LedgerTransaction existing, PostTransactionCommand command) {
                Map<EntryContent, Long> existingEntries = countByContent(existing.getEntries().stream()
                                .map(entry -> new EntryContent(entry.getAccountId(), entry.getAmount(),
                                                entry.getEntryType()))
                                .toList());
                Map<EntryContent, Long> commandEntries = countByContent(command.getEntries().stream()
                                .map(entry -> new EntryContent(entry.getAccountId(),
                                                Money.of(entry.getAmount(), entry.getCurrency()),
                                                entry.getEntryType()))
                                .toList());

                if (existing.getEventType() != command.getEventType() || !existingEntries.equals(commandEntries)) {
                        throw new DuplicateExternalIdException(command.getExternalId());
                }
                return toReplayedDto(existing);
        }

        /** Counts equal entries, so the comparison ignores order but not repetition. */
        private Map<EntryContent, Long> countByContent(List<EntryContent> entries) {
                return entries.stream().collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        }

        private record EntryContent(UUID accountId, Money amount, EntryType entryType) {
        }

        /**
         * Loads and locks the given accounts.
         * Uses pessimistic locking to ensure serialized access.
         */
        private Map<UUID, Account> lockAccounts(List<UUID> accountIds) {
                // 1. Remove duplicatas (distinct) para não travar o mesmo ID duas vezes
                // 2. Ordena os UUIDs (Comparable) para garantir a ordem de travamento
                // 3. Coleta para LISTA (que mantém a ordem)
                List<UUID> sortedAccountIds = accountIds.stream()
                                .distinct()
                                .sorted()
                                .toList(); // Java 16+ ou .collect(Collectors.toList())

                Map<UUID, Account> accounts = new HashMap<>();

                // Agora sim: iteração determinística
                for (UUID accountId : sortedAccountIds) {
                        AccountJpaEntity entity = accountRepository.findByIdWithLock(accountId)
                                        .orElseThrow(() -> new InvalidAccountException(
                                                        "Account not found: " + accountId));

                        accounts.put(accountId, accountMapper.toDomain(entity));
                }
                return accounts;
        }

        /**
         * Validates all accounts can accept transactions and currencies match.
         */
        private void validateAccounts(PostTransactionCommand command, Map<UUID, Account> accounts) {
                for (EntryCommand entryCmd : command.getEntries()) {
                        Account account = accounts.get(entryCmd.getAccountId());

                        // Validate account can accept transactions
                        account.validateCanAcceptTransaction();

                        // Validate currency matches
                        account.validateCurrency(entryCmd.getCurrency());
                }
        }

        /**
         * Rejects the entries if they would leave any account with a negative balance.
         * Must run while the accounts are locked; otherwise two concurrent transfers
         * could both see the same balance and spend it twice.
         */
        private void validateFunds(Map<UUID, Account> accounts, List<LedgerEntry> newEntries) {
                for (Account account : accounts.values()) {
                        BigDecimal balance = balanceService.getBalance(account.getAccountId()).getBalance();
                        for (LedgerEntry entry : newEntries) {
                                if (entry.getAccountId().equals(account.getAccountId())) {
                                        balance = balance.add(signedAmount(account, entry));
                                }
                        }
                        if (balance.signum() < 0) {
                                throw new InvalidTransactionException(
                                                "Insufficient funds in account " + account.getAccountId());
                        }
                }
        }

        private BigDecimal signedAmount(Account account, LedgerEntry entry) {
                boolean increases = switch (account.getAccountType()) {
                        case ASSET, EXPENSE -> entry.isDebit();
                        case LIABILITY, EQUITY, REVENUE -> !entry.isDebit();
                };
                BigDecimal amount = entry.getAmount().getAmount();
                return increases ? amount : amount.negate();
        }

        /**
         * Creates ledger entries from command.
         */
        private List<LedgerEntry> createEntries(PostTransactionCommand command, Map<UUID, Account> accounts) {
                // We need a transaction ID for the entries, but we don't have it yet
                // The LedgerTransaction.create will assign the same transaction ID to all
                // entries
                UUID transactionId = UUID.randomUUID();
                Instant eventTime = Instant.now();

                return command.getEntries().stream()
                                .map(entryCmd -> LedgerEntry.create(
                                                transactionId,
                                                entryCmd.getAccountId(),
                                                Money.of(entryCmd.getAmount(), entryCmd.getCurrency()),
                                                entryCmd.getEntryType(),
                                                command.getEventType(),
                                                eventTime))
                                .collect(Collectors.toList());
        }

        /** Marks the DTO as the answer to a retry, not to a new transaction. */
        private TransactionDto toReplayedDto(LedgerTransaction transaction) {
                TransactionDto dto = toDto(transaction);
                dto.setReplayed(true);
                return dto;
        }

        /**
         * Converts LedgerTransaction domain model to DTO.
         */
        private TransactionDto toDto(LedgerTransaction transaction) {
                List<LedgerEntryDto> entryDtos = transaction.getEntries().stream()
                                .map(this::toEntryDto)
                                .collect(Collectors.toList());

                return new TransactionDto(
                                transaction.getTransactionId(),
                                transaction.getExternalId(),
                                transaction.getEventType(),
                                transaction.getStatus(),
                                transaction.getCreatedAt(),
                                entryDtos,
                                transaction.getReversalTransactionId().orElse(null));
        }

        /**
         * Converts LedgerEntry domain model to DTO.
         */
        private LedgerEntryDto toEntryDto(LedgerEntry entry) {
                return new LedgerEntryDto(
                                entry.getLedgerEntryId(),
                                entry.getTransactionId(),
                                entry.getAccountId(),
                                entry.getAmount().getAmount(),
                                entry.getAmount().getCurrencyCode(),
                                entry.getEntryType(),
                                entry.getEventType(),
                                entry.getEventTime(),
                                entry.getRecordedAt());
        }
}
