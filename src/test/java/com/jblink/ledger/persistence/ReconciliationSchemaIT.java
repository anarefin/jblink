package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.persistence.entity.ExternalTransactionRow;
import com.jblink.ledger.persistence.entity.MatchingRuleRow;
import com.jblink.ledger.persistence.repository.ExternalTransactionRepository;
import com.jblink.ledger.persistence.repository.MatchingRuleRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket 35 schema (02 §2.13): an upload's rows are stored in batches, statement ids are unique
 * only within one upload, and matching rules are read, updated and deleted by id.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class ReconciliationSchemaIT {

  @Autowired ExternalTransactionRepository externals;
  @Autowired MatchingRuleRepository rules;
  @Autowired TransactionTemplate tx;

  @Test
  void anUploadsRowsAreStoredInBatches() {
    String upload = "upload_" + UUID.randomUUID();
    List<ExternalTransactionRow> rows = new ArrayList<>();
    IntStream.range(0, 2_500)
        .forEach(i ->
            rows.add(
                new ExternalTransactionRow(
                    "ext_" + i,
                    new BigDecimal("100.123456789012345678"),
                    "ref_" + i,
                    "USD",
                    "row " + i,
                    Instant.parse("2024-01-01T10:00:00Z"))));

    inTx(() -> externals.insert(upload, "bank", rows));

    assertThat(inTx(() -> externals.countByUpload(upload))).isEqualTo(2_500);
    assertThat(inTx(() -> externals.countByUpload("upload_missing"))).isZero();
    assertThat(
            query(
                "SELECT amount || '|' || source FROM"
                    + " ledger.external_transactions WHERE upload_id = '"
                    + upload
                    + "' AND id = 'ext_7'"))
        .containsExactly("100.123456789012345678|bank");
  }

  @Test
  void aStatementIdIsUniqueOnlyWithinOneUpload() {
    ExternalTransactionRow row =
        new ExternalTransactionRow(
            "ext_dup", BigDecimal.ONE, "r", "USD", "d", Instant.parse("2024-01-01T00:00:00Z"));
    String upload = "upload_" + UUID.randomUUID();

    assertThatThrownBy(() -> inTx(() -> externals.insert(upload, "s", List.of(row, row))))
        .hasMessageContaining("external_transactions_pkey");
    assertThat(inTx(() -> externals.countByUpload(upload))).isZero();
    inTx(() -> externals.insert(upload, "s", List.of(row)));
    // The same id in another upload is fine.
    inTx(() -> externals.insert("upload_" + UUID.randomUUID(), "s", List.of(row)));
  }

  @Test
  void aMatchingRuleIsReadUpdatedAndDeleted() {
    String id = "rule_" + UUID.randomUUID();
    MatchingRuleRow created = inTx(() -> rules.insert(id, "n", "d", "[{\"field\":\"amount\"}]"));
    assertThat(created.ruleId()).isEqualTo(id);
    assertThat(created.criteria()).contains("\"field\"");

    assertThat(inTx(() -> rules.find(id))).isPresent();
    assertThat(inTx(() -> rules.find("rule_missing"))).isEmpty();
    assertThat(inTx(() -> rules.update("rule_missing", "x", null, "[]"))).isEmpty();
    assertThat(inTx(() -> rules.delete("rule_missing"))).isZero();

    MatchingRuleRow updated = inTx(() -> rules.update(id, "n2", null, "[]")).orElseThrow();
    assertThat(updated.name()).isEqualTo("n2");
    assertThat(updated.description()).isNull();
    assertThat(updated.createdAt()).isEqualTo(created.createdAt());
    assertThat(updated.updatedAt()).isAfter(created.updatedAt());
    assertThat(inTx(() -> rules.delete(id))).isEqualTo(1);
    assertThat(inTx(() -> rules.find(id))).isEmpty();
  }

  private <T> T inTx(Supplier<T> work) {
    return tx.execute(s -> work.get());
  }

  private static List<String> query(String sql) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<String> out = new ArrayList<>();
      while (rs.next()) {
        out.add(rs.getString(1));
      }
      return out;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
