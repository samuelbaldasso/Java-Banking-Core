package com.sbaldasso.java_banking_core.domain.exception;

import java.util.UUID;

/**
 * Thrown when an external ID already belongs to a transaction with different
 * content, so the request is not a retry.
 */
public class DuplicateExternalIdException extends DomainException {

    public DuplicateExternalIdException(UUID externalId) {
        super("External ID is already used by another transaction: " + externalId);
    }
}
