package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.AccountEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Accounts of the bound tenant only: every query runs under RLS (02 §3). */
public interface AccountRepository extends JpaRepository<AccountEntity, Long> {

  Optional<AccountEntity> findByAccountId(String accountId);
}
