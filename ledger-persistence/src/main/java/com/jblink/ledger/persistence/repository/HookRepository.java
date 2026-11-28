package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.HookEntity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Hooks (02 §2.12, ticket 27); every method runs under RLS in the bound tenant. */
public interface HookRepository extends JpaRepository<HookEntity, Long> {

  Optional<HookEntity> findByHookId(String hookId);

  List<HookEntity> findAllByOrderByIdAsc();

  List<HookEntity> findByTypeOrderByIdAsc(String type);

  /** The active hooks of {@code type}, in registration order. */
  @Query(
      value = "SELECT * FROM ledger.hooks WHERE type = :type AND active ORDER BY id",
      nativeQuery = true)
  List<HookEntity> findActive(@Param("type") String type);

  @Modifying
  @Query(value = "DELETE FROM ledger.hooks WHERE hook_id = :hookId", nativeQuery = true)
  int deleteByHookId(@Param("hookId") String hookId);

  /**
   * Records one call (08 §2): {@code last_run = at}, and {@code last_success = at} when it
   * succeeded.
   */
  @Modifying
  @Query(
      value =
          "UPDATE ledger.hooks SET last_run = :at,"
              + " last_success = CASE WHEN :success THEN :at ELSE last_success END"
              + " WHERE hook_id = :hookId",
      nativeQuery = true)
  int recordRun(
      @Param("hookId") String hookId, @Param("at") Instant at, @Param("success") boolean success);
}
