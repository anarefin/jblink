package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.LedgerEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Ledgers of the bound tenant only: every query runs under RLS (02 §3). */
public interface LedgerRepository extends JpaRepository<LedgerEntity, Long> {

  Optional<LedgerEntity> findByLedgerId(String ledgerId);

  long countByTenantId(String tenantId);

  @Modifying
  @Query(
      value = "UPDATE ledger.ledgers SET name = :name WHERE ledger_id = :ledgerId",
      nativeQuery = true)
  int rename(@Param("ledgerId") String ledgerId, @Param("name") String name);
}
