package com.sbaldasso.java_banking_core.infrastructure.persistence.repository;

import com.sbaldasso.java_banking_core.domain.valueobject.AccountType;
import com.sbaldasso.java_banking_core.infrastructure.persistence.entity.AccountJpaEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for Account entities.
 * Provides pessimistic locking for transaction processing.
 */
@Repository
public interface AccountJpaRepository extends JpaRepository<AccountJpaEntity, UUID> {

    /**
     * Finds an account by ID with pessimistic write lock.
     * This ensures serialized access during transaction processing.
     * 
     * @param accountId The account ID
     * @return Optional containing the locked account
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM AccountJpaEntity a WHERE a.accountId = :accountId")
    Optional<AccountJpaEntity> findByIdWithLock(@Param("accountId") UUID accountId);

    Page<AccountJpaEntity> findByOwnerId(String ownerId, Pageable pageable);

    /**
     * Finds only what an authorization check needs. Neither field ever changes, so
     * no lock is required.
     */
    @Query("SELECT a.accountId AS accountId, a.accountType AS accountType, a.ownerId AS ownerId "
            + "FROM AccountJpaEntity a WHERE a.accountId IN :accountIds")
    List<AccountOwnership> findOwnership(@Param("accountIds") Collection<UUID> accountIds);

    interface AccountOwnership {
        UUID getAccountId();

        AccountType getAccountType();

        String getOwnerId();
    }
}
