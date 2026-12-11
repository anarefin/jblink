package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

/**
 * Consumer-side dedupe for the stream worker (jledger 07, D-107; V107.1 {@code
 * processed_messages}). The worker records a message's key in the same database transaction as
 * the posting it caused, so the key exists exactly when the posting committed. Tenant-scoped by
 * RLS; {@code tenant_id} defaults from {@code app.tenant_id}.
 */
@Repository
public class ProcessedMessageRepository {

  static final String RECORD =
      """
      INSERT INTO ledger.processed_messages (message_key, transaction_id)
      VALUES (:key, :transactionId)
      ON CONFLICT (tenant_id, message_key) DO NOTHING
      """;

  private final EntityManager entityManager;

  public ProcessedMessageRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /**
   * Records {@code messageKey} as processed by the posting {@code transactionId}.
   *
   * @return {@code true} when recorded now, {@code false} when the key was already recorded
   */
  public boolean record(String messageKey, String transactionId) {
    return entityManager
            .createNativeQuery(RECORD)
            .setParameter("key", messageKey)
            .setParameter("transactionId", transactionId)
            .executeUpdate()
        == 1;
  }
}
