package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.AccountEntity;
import com.jblink.ledger.persistence.repository.AccountQueryRepository;
import com.jblink.ledger.persistence.repository.AccountRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket 30 schema (02 §2.5, §3; D-10; 10 §6): accounts carry the RLS template, numbers are unique
 * per tenant only, tenants cannot read or filter each other's accounts, and an account blocks the
 * deletion of its identity.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class AccountSchemaIT {

  @Autowired AccountRepository accounts;
  @Autowired AccountQueryRepository queries;
  @Autowired TransactionTemplate tx;

  String tenantA;
  String tenantB;
  String accountA;
  String accountB;
  String[] refsA;
  String[] refsB;

  @BeforeEach
  void seed() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    sql("INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')", tenantA, tenantB);
    refsA = refs(tenantA);
    refsB = refs(tenantB);
    accountA = "acc_" + UUID.randomUUID();
    accountB = "acc_" + UUID.randomUUID();
    insertAccount(tenantA, accountA, "1234567890", refsA);
    insertAccount(tenantB, accountB, "1234567890", refsB);
  }

  @Test
  void accountsCarryTheRlsTemplate() {
    assertThat(
            query(
                "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                    + " WHERE oid = 'ledger.accounts'::regclass"))
        .containsExactly("true,true");
    assertThat(
            query(
                "SELECT count(*) FROM pg_policies WHERE schemaname = 'ledger'"
                    + " AND tablename = 'accounts' AND policyname = 'tenant_isolation'"))
        .containsExactly("1");
  }

  // D-10: the same number in another tenant is accepted (seed), a second one in a tenant is not.
  @Test
  void aNumberIsUniqueWithinItsTenantOnly() {
    AccountEntity duplicate = entity("acc_" + UUID.randomUUID(), "1234567890", refsA);

    assertThatThrownBy(() -> inTenant(tenantA, () -> accounts.saveAndFlush(duplicate)))
        .hasMessageContaining("uq_account_number");

    AccountEntity other = entity("acc_" + UUID.randomUUID(), "999", refsA);
    AccountEntity saved = inTenant(tenantA, () -> accounts.saveAndFlush(other));
    assertThat(saved.getTenantId()).isEqualTo(tenantA);
    assertThat(saved.getCreatedAt()).isNotNull();
    assertThat(saved.getMetaData()).isEmpty();
  }

  @Test
  void tenantsCannotSeeOrFilterEachOthersAccounts() {
    inTenant(
        tenantA,
        () -> {
          assertThat(accounts.findByAccountId(accountB)).isEmpty();
          assertThat(accounts.findByAccountId(accountA)).isPresent();
          FilterQuery byNumber =
              new FilterQuery(
                  List.of(FilterCondition.of("number", FilterOperator.EQ, "1234567890")),
                  LogicalOperator.AND,
                  10,
                  0,
                  null,
                  SortOrder.DESC,
                  true);
          assertThat(queries.find(byNumber))
              .extracting(AccountEntity::getAccountId)
              .containsExactly(accountA);
          assertThat(queries.count(byNumber)).isEqualTo(1);
          return null;
        });
  }

  @Test
  void aTransactionWithoutATenantSeesNoAccounts() {
    Long count = tx.execute(s -> accounts.count());
    assertThat(count).isZero();
  }

  @Test
  void anAccountBlocksTheDeletionOfItsIdentity() {
    assertThatThrownBy(() -> sql("DELETE FROM ledger.identity WHERE identity_id = ?", refsA[1]))
        .hasMessageContaining("accounts_identity_id_fkey");
  }

  /** ledger, identity, balance ids seeded for {@code tenant}. */
  private static String[] refs(String tenant) throws SQLException {
    String ledger = "ldg_" + UUID.randomUUID();
    String identity = "idt_" + UUID.randomUUID();
    String balance = "bln_" + UUID.randomUUID();
    sql(
        "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'l')",
        tenant,
        ledger);
    sql(
        "INSERT INTO ledger.identity (tenant_id, identity_id, first_name) VALUES (?, ?, 'Ann')",
        tenant,
        identity);
    sql(
        "INSERT INTO ledger.balances (tenant_id, balance_id, ledger_id, currency)"
            + " VALUES (?, ?, ?, 'USD')",
        tenant,
        balance,
        ledger);
    return new String[] {ledger, identity, balance};
  }

  private static void insertAccount(String tenant, String id, String number, String[] refs)
      throws SQLException {
    sql(
        "INSERT INTO ledger.accounts (tenant_id, account_id, name, number, bank_name, currency,"
            + " ledger_id, identity_id, balance_id) VALUES (?, ?, 'n', ?, 'b', 'USD', ?, ?, ?)",
        tenant,
        id,
        number,
        refs[0],
        refs[1],
        refs[2]);
  }

  private static AccountEntity entity(String id, String number, String[] refs) {
    return new AccountEntity(id, "n", number, "b", "USD", refs[0], refs[1], refs[2]);
  }

  private <T> T inTenant(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
  }

  private static void sql(String sql, String... args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.execute();
    }
  }

  private static List<String> query(String sql, String... args) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      List<String> rows = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(rs.getString(1));
        }
      }
      return rows;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
