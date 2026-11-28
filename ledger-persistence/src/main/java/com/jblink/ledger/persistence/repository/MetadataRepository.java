package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.hibernate.Session;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /{entity-id}/metadata} writes (05 §9), a port of Jblink {@code database/metadata.go}.
 * Each merge is one {@code UPDATE … SET meta_data = meta_data || :patch}: the database merges, so
 * concurrent updates to different keys all survive (never read-modify-write). Rows of other tenants
 * are invisible under RLS, so they are simply not found.
 */
@Repository
public class MetadataRepository {

  /** An object, or {@code {}} for a stored non-object (concatenating one would give an array). */
  private static final String CURRENT =
      "(CASE WHEN jsonb_typeof(meta_data) = 'object' THEN meta_data"
          + " ELSE CAST('{}' AS jsonb) END)";

  private static final String PATCH = "CAST(:patch AS jsonb)";

  /** D-9, 03 §15: the flag keys never reach a transaction row, whatever the caller strips. */
  private static final String TRANSACTION_PATCH =
      "("
          + PATCH
          + " - 'allow_overdraft' - 'overdraft_limit' - 'inflight' - 'atomic'"
          + " - 'QUEUED_PARENT_TRANSACTION')";

  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private final EntityManager entityManager;

  public MetadataRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** The ledger's merged {@code meta_data}, or empty when the tenant has no such ledger. */
  public Optional<Map<String, Object>> mergeLedger(String ledgerId, Map<String, Object> patch) {
    return mergeOne("ledger.ledgers", "ledger_id", ledgerId, patch);
  }

  /** The balance's merged {@code meta_data}, or empty when the tenant has no such balance. */
  public Optional<Map<String, Object>> mergeBalance(String balanceId, Map<String, Object> patch) {
    return mergeOne("ledger.balances", "balance_id", balanceId, patch);
  }

  /**
   * The identity's merged {@code meta_data}, or empty when the tenant has no such identity. {@code
   * tokenized_fields} is server-owned (07 §8): the patch's copy is dropped and the stored one kept.
   */
  public Optional<Map<String, Object>> mergeIdentity(String identityId, Map<String, Object> patch) {
    List<String> rows =
        session()
            .createNativeQuery(
                "UPDATE ledger.identity SET meta_data = "
                    + CURRENT
                    + " || ("
                    + PATCH
                    + " - 'tokenized_fields')"
                    + " WHERE identity_id = :id RETURNING CAST(meta_data AS text)",
                String.class)
            .setParameter("patch", JSON.writeValueAsString(patch))
            .setParameter("id", identityId)
            .getResultList();
    return rows.stream().findFirst().map(MetadataRepository::decode);
  }

  /**
   * Merges into the transaction and every row whose {@code parent_transaction} it is (its queue
   * copy, split legs, commits and voids), as Jblink does. The immutability trigger still refuses
   * any change but {@code meta_data} (TXN-1).
   *
   * @return each touched row's {@code transaction_id} and merged {@code meta_data}; empty when
   *     nothing matched
   */
  public Map<String, Map<String, Object>> mergeTransaction(
      String transactionId, Map<String, Object> patch) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        session()
            .createNativeQuery(
                "UPDATE ledger.transactions SET meta_data = "
                    + CURRENT
                    + " || "
                    + TRANSACTION_PATCH
                    + " WHERE transaction_id = :id OR parent_transaction = :id"
                    + " RETURNING transaction_id, CAST(meta_data AS text)",
                Object[].class)
            .setParameter("patch", JSON.writeValueAsString(patch))
            .setParameter("id", transactionId)
            .getResultList();
    Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
    for (Object[] row : rows) {
      merged.put((String) row[0], decode((String) row[1]));
    }
    return merged;
  }

  private Optional<Map<String, Object>> mergeOne(
      String table, String idColumn, String id, Map<String, Object> patch) {
    List<String> rows =
        session()
            .createNativeQuery(
                "UPDATE "
                    + table
                    + " SET meta_data = "
                    + CURRENT
                    + " || "
                    + PATCH
                    + " WHERE "
                    + idColumn
                    + " = :id RETURNING CAST(meta_data AS text)",
                String.class)
            .setParameter("patch", JSON.writeValueAsString(patch))
            .setParameter("id", id)
            .getResultList();
    return rows.stream().findFirst().map(MetadataRepository::decode);
  }

  private static Map<String, Object> decode(@Nullable String json) {
    if (json == null) {
      return new LinkedHashMap<>();
    }
    Map<String, Object> map = JSON.readValue(json, MAP);
    return map == null ? new LinkedHashMap<>() : map;
  }

  private Session session() {
    return entityManager.unwrap(Session.class);
  }
}
