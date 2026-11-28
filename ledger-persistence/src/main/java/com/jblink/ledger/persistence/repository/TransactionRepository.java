package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.TransactionEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Transactions of the bound tenant (RLS). Rows are insert-only (TXN-1). */
public interface TransactionRepository extends JpaRepository<TransactionEntity, Long> {

  Optional<TransactionEntity> findByTransactionId(String transactionId);

  Optional<TransactionEntity> findByReference(String reference);

  /** 03 §4 step 4: the reference check made under the balance lock. */
  boolean existsByReference(String reference);
}
