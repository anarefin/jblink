package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.ApiKeyEntity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * API keys (02 §2.11). Every method runs under RLS except {@link #findCandidatesByPrefix}, which
 * calls the {@code SECURITY DEFINER} lookup used before the tenant is known (07 §4.3).
 */
public interface ApiKeyRepository extends JpaRepository<ApiKeyEntity, Long> {

  Optional<ApiKeyEntity> findByApiKeyId(String apiKeyId);

  List<ApiKeyEntity> findByOwnerIdOrderByCreatedAtDesc(String ownerId);

  /** Keys of any tenant whose stored prefix is {@code prefix}; usually zero or one. */
  @Query(value = "SELECT * FROM ledger.find_api_key_by_prefix(:prefix)", nativeQuery = true)
  List<ApiKeyEntity> findCandidatesByPrefix(@Param("prefix") String prefix);

  @Modifying
  @Query(
      value = "UPDATE ledger.api_keys SET last_used_at = :at WHERE api_key_id = :apiKeyId",
      nativeQuery = true)
  int touchLastUsed(@Param("apiKeyId") String apiKeyId, @Param("at") Instant at);
}
