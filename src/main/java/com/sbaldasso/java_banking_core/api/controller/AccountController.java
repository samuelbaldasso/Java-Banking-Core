package com.sbaldasso.java_banking_core.api.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import com.sbaldasso.java_banking_core.application.dto.AccountDto;
import com.sbaldasso.java_banking_core.application.service.AccountApplicationService;
import com.sbaldasso.java_banking_core.domain.valueobject.AccountType;
import com.sbaldasso.java_banking_core.infrastructure.security.AccountAccess;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/**
 * REST controller for account operations.
 */
@RestController
@RequestMapping("/api/v1/accounts")
public class AccountController {

    private final AccountApplicationService accountService;
    private final AccountAccess accountAccess;

    public AccountController(AccountApplicationService accountService, AccountAccess accountAccess) {
        this.accountService = accountService;
        this.accountAccess = accountAccess;
    }

    /**
     * Creates a new account.
     * POST /api/v1/accounts
     */
    @PostMapping
    public ResponseEntity<AccountDto> createAccount(@Valid @RequestBody CreateAccountRequest request) {
        AccountDto account = accountService.createAccount(
                request.getAccountType(),
                request.getCurrency(),
                request.getAccountNumber(),
                request.getOwnerId());
        return ResponseEntity.status(HttpStatus.CREATED).body(account);
    }

    /**
     * Gets an account by ID.
     * GET /api/v1/accounts/{accountId}
     */
    @GetMapping("/{accountId}")
    @PreAuthorize("@accountAccess.canRead(#accountId)")
    public ResponseEntity<AccountDto> getAccount(@PathVariable UUID accountId) {
        AccountDto account = accountService.getAccount(accountId);
        return ResponseEntity.ok(account);
    }

    /**
     * Lists accounts with pagination: all of them for an ADMIN, and only their own
     * for a USER.
     * GET /api/v1/accounts?page=0&size=20&sort=createdAt,desc
     * 
     * @param pageable Pagination parameters (page, size, sort)
     * @return Paginated list of accounts
     */
    @GetMapping
    public ResponseEntity<Page<AccountDto>> listAccounts(Pageable pageable) {
        Page<AccountDto> accounts = accountAccess.isAdmin()
                ? accountService.listAccounts(pageable)
                : accountService.listAccountsOwnedBy(accountAccess.callerId(), pageable);
        return ResponseEntity.ok(accounts);
    }

    /**
     * Blocks an account.
     * POST /api/v1/accounts/{accountId}/block
     */
    @PostMapping("/{accountId}/block")
    public ResponseEntity<AccountDto> blockAccount(@PathVariable UUID accountId) {
        AccountDto account = accountService.blockAccount(accountId);
        return ResponseEntity.ok(account);
    }

    /**
     * Unblocks an account.
     * POST /api/v1/accounts/{accountId}/unblock
     */
    @PostMapping("/{accountId}/unblock")
    public ResponseEntity<AccountDto> unblockAccount(@PathVariable UUID accountId) {
        AccountDto account = accountService.unblockAccount(accountId);
        return ResponseEntity.ok(account);
    }

    /**
     * Closes an account.
     * POST /api/v1/accounts/{accountId}/close
     */
    @PostMapping("/{accountId}/close")
    public ResponseEntity<AccountDto> closeAccount(@PathVariable UUID accountId) {
        AccountDto account = accountService.closeAccount(accountId);
        return ResponseEntity.ok(account);
    }

    /**
     * Request DTO for creating an account.
     */
    public static class CreateAccountRequest {
        @NotNull
        private AccountType accountType;
        @NotBlank
        private String currency;
        private String accountNumber;
        // Subject ("sub" claim) of the owner's token; null for an internal account
        @Size(min = 1, max = 255)
        private String ownerId;

        public AccountType getAccountType() {
            return accountType;
        }

        public void setAccountType(AccountType accountType) {
            this.accountType = accountType;
        }

        public String getCurrency() {
            return currency;
        }

        public void setCurrency(String currency) {
            this.currency = currency;
        }

        public String getAccountNumber() {
            return accountNumber;
        }

        public void setAccountNumber(String accountNumber) {
            this.accountNumber = accountNumber;
        }

        public String getOwnerId() {
            return ownerId;
        }

        public void setOwnerId(String ownerId) {
            this.ownerId = ownerId;
        }
    }
}
