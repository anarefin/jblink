package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.LedgerEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Ledgers (02 §2.2). */
public interface LedgerRepository extends JpaRepository<LedgerEntity, Long> {

  /** The general ledger's stored id (02 §2.2, ID-3), seeded by migration V3.1. */
  String GENERAL_LEDGER_ID = "general_ledger_id";

  /** The general ledger's name. */
  String GENERAL_LEDGER_NAME = "General Ledger";

  Optional<LedgerEntity> findByLedgerId(String ledgerId);

  @Modifying
  @Query(
      value = "UPDATE ledger.ledgers SET name = :name WHERE ledger_id = :ledgerId",
      nativeQuery = true)
  int rename(@Param("ledgerId") String ledgerId, @Param("name") String name);
}
