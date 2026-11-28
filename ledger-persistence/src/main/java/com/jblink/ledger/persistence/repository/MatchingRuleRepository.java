package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.MatchingRuleRow;
import jakarta.persistence.EntityManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.hibernate.Session;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * Matching rules (02 §2.13, 05 §11) of the bound tenant, a port of Jblink {@code
 * database/reconciliation.go} ({@code RecordMatchingRule}, {@code GetMatchingRule}, {@code
 * UpdateMatchingRule}, {@code DeleteMatchingRule}). Rows of other tenants are invisible under RLS,
 * so they are simply not found.
 */
@Repository
public class MatchingRuleRepository {

  private static final String COLUMNS =
      "rule_id, name, description, criteria::text, created_at, updated_at";

  private final EntityManager entityManager;

  public MatchingRuleRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** Inserts a rule; {@code created_at} and {@code updated_at} are the transaction time. */
  public MatchingRuleRow insert(
      String ruleId, String name, @Nullable String description, String criteriaJson) {
    return one(
            "INSERT INTO ledger.matching_rules (rule_id, name, description, criteria)"
                + " VALUES (?, ?, ?, CAST(? AS jsonb)) RETURNING "
                + COLUMNS,
            ruleId,
            name,
            description,
            criteriaJson)
        .orElseThrow();
  }

  /** The rule, or empty when the tenant has none with that id. */
  public Optional<MatchingRuleRow> find(String ruleId) {
    return one("SELECT " + COLUMNS + " FROM ledger.matching_rules WHERE rule_id = ?", ruleId);
  }

  /**
   * Replaces name, description and criteria and advances {@code updated_at}; empty when the tenant
   * has no such rule.
   */
  public Optional<MatchingRuleRow> update(
      String ruleId, String name, @Nullable String description, String criteriaJson) {
    return one(
        "UPDATE ledger.matching_rules SET name = ?, description = ?,"
            + " criteria = CAST(? AS jsonb), updated_at = clock_timestamp()"
            + " WHERE rule_id = ? RETURNING "
            + COLUMNS,
        name,
        description,
        criteriaJson,
        ruleId);
  }

  /** Deletes the rule; returns the number of rows deleted (0 or 1). */
  public int delete(String ruleId) {
    return entityManager
        .createNativeQuery("DELETE FROM ledger.matching_rules WHERE rule_id = :ruleId")
        .setParameter("ruleId", ruleId)
        .executeUpdate();
  }

  private Optional<MatchingRuleRow> one(String sql, @Nullable String... params) {
    return entityManager
        .unwrap(Session.class)
        .doReturningWork(connection -> {
          try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
              ps.setString(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
              return rs.next() ? Optional.of(row(rs)) : Optional.<MatchingRuleRow>empty();
            }
          }
        });
  }

  private static MatchingRuleRow row(ResultSet rs) throws SQLException {
    return new MatchingRuleRow(
        rs.getString(1),
        rs.getString(2),
        rs.getString(3),
        rs.getString(4),
        rs.getObject(5, OffsetDateTime.class).toInstant(),
        rs.getObject(6, OffsetDateTime.class).toInstant());
  }
}
