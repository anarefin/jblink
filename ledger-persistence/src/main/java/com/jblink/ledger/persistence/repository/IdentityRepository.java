package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.IdentityEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Identities of the bound tenant only: every query runs under RLS (02 §3). */
public interface IdentityRepository extends JpaRepository<IdentityEntity, Long> {

  Optional<IdentityEntity> findByIdentityId(String identityId);

  boolean existsByIdentityId(String identityId);

  /**
   * The row locked {@code FOR UPDATE}, so a field update or tokenization reads and writes {@code
   * meta_data.tokenized_fields} without racing another one.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT i FROM IdentityEntity i WHERE i.identityId = :identityId")
  Optional<IdentityEntity> findByIdentityIdForUpdate(@Param("identityId") String identityId);

  /**
   * Hard delete (08 §7); a balance or account still naming the identity fails its foreign key.
   *
   * @return the number of rows deleted (0 when the tenant has no such identity)
   */
  @Modifying
  @Query(value = "DELETE FROM ledger.identity WHERE identity_id = :identityId", nativeQuery = true)
  int deleteByIdentityId(@Param("identityId") String identityId);
}
