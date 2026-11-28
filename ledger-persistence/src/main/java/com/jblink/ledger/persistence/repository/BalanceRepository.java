package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.BalanceEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Balances of the bound tenant (RLS); amounts are never written through this repository. */
public interface BalanceRepository extends JpaRepository<BalanceEntity, Long> {

  Optional<BalanceEntity> findByBalanceId(String balanceId);

  /** An indicator balance such as {@code @World}; {@code ledgerId} is the stored form. */
  Optional<BalanceEntity> findByLedgerIdAndIndicatorAndCurrency(
      String ledgerId, String indicator, String currency);
}
