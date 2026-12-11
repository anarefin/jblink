package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

/**
 * Partition maintenance of {@code ledger.ledger_events} (jledger 10, V110.1): it calls the SECURITY
 * DEFINER function that creates missing monthly partitions and reads or writes no tenant row.
 */
@Repository
@TouchesNoTenantTable
public class LedgerEventPartitionRepository {

  private final EntityManager entityManager;

  public LedgerEventPartitionRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /**
   * Creates the missing monthly partitions from this month through {@code monthsAhead} months
   * ahead; idempotent.
   *
   * @return the partitions created
   */
  public int ensurePartitions(int monthsAhead) {
    return ((Number)
            entityManager
                .createNativeQuery("SELECT ledger.ensure_ledger_events_partitions(:months)")
                .setParameter("months", monthsAhead)
                .getSingleResult())
        .intValue();
  }
}
