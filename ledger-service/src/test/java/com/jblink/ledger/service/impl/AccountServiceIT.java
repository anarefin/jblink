package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.AccountNumberGenerator;
import com.jblink.ledger.service.AccountService;
import com.jblink.ledger.service.AccountService.Include;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.IdentityService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Account;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.IdentityFields;
import com.jblink.ledger.service.model.NewAccount;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 05 §8, 08 §8, D-7, D-10 against PostgreSQL. Ports Jblink {@code account_test.go} (scenario names
 * in the comments); the generator is a stub here (the HTTP adapter has its own WireMock test).
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, AccountServiceIT.Generator.class})
class AccountServiceIT {

  @Autowired AccountService accounts;
  @Autowired BalanceService balances;
  @Autowired IdentityService identities;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired StubGenerator generator;

  String tenant;
  String ledger;
  String person;
  String organisation;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("accounts", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("main", Map.of()))).ledgerId();
    person = as(() -> identities.create(identity(null, "Ann", "Bello"))).identityId();
    organisation = as(() -> identities.create(identity("Acme Ltd", null, null))).identityId();
    generator.reset();
  }

  @AfterEach
  void noGenerator() {
    generator.reset();
  }

  // TestCreateAccount: with a balance_id its ledger, identity and currency are copied.
  @Test
  void anAccountOnAnExistingBalanceTakesTheBalancesLedgerIdentityAndCurrency() {
    Balance balance = balance(ledger, "NGN", person);

    Account created =
        as(() ->
            accounts.create(
                new NewAccount(
                    balance.balanceId(),
                    null,
                    organisation,
                    null,
                    "Test Account",
                    "123456789",
                    "Test Bank",
                    Map.of("key", "value"))));

    assertThat(created.accountId()).startsWith("acc_");
    assertThat(created.balanceId()).isEqualTo(balance.balanceId());
    assertThat(created.ledgerId()).isEqualTo(ledger);
    assertThat(created.identityId()).isEqualTo(person);
    assertThat(created.currency()).isEqualTo("NGN");
    assertThat(created.name()).isEqualTo("Test Account");
    assertThat(created.number()).isEqualTo("123456789");
    assertThat(created.bankName()).isEqualTo("Test Bank");
    assertThat(created.metaData()).containsEntry("key", "value");
    assertThat(generator.calls.get()).isZero();
    assertThat(balanceCount()).isEqualTo(1);
  }

  @Test
  void aBalanceWithoutAnIdentityKeepsTheRequestsIdentity() {
    Balance balance = balance(ledger, "USD", null);

    Account created =
        as(() -> accounts.create(onBalance(balance.balanceId(), person, "1000000001")));

    assertThat(created.identityId()).isEqualTo(person);
    assertCode(
        () -> accounts.create(onBalance(balance.balanceId(), null, "1000000002")),
        ErrorCode.GEN_VALIDATION_ERROR);
    // 08 §7: only the account names the identity, and it still blocks the delete.
    assertCode(
        () -> {
          identities.delete(person);
          return null;
        },
        ErrorCode.GEN_CONFLICT);
  }

  // D-7: without a balance_id a balance is created with the account, never looked up.
  @Test
  void withoutABalanceIdANewBalanceIsCreatedAndAnnounced() {
    Account created = as(() -> accounts.create(fresh(person, "USD", "2000000001")));

    Balance balance = as(() -> balances.get(created.balanceId(), false));
    assertThat(balance.ledgerId()).isEqualTo(ledger);
    assertThat(balance.identityId()).isEqualTo(person);
    assertThat(balance.currency()).isEqualTo("USD");
    assertThat(created.ledgerId()).isEqualTo(ledger);
    assertThat(created.currency()).isEqualTo("USD");
    assertThat(
            query(
                "SELECT payload->>'event' FROM ledger.outbox_events"
                    + " WHERE tenant_id = ? AND aggregate_id = ? AND event_type = 'WEBHOOK'",
                tenant,
                created.balanceId()))
        .containsExactly("balance.created");
  }

  @Test
  void anAccountCanLiveInTheGeneralLedger() {
    Account created =
        as(() ->
            accounts.create(
                new NewAccount(
                    null,
                    "general_ledger_id",
                    person,
                    "USD",
                    null,
                    "2100000001",
                    "Bank",
                    Map.of())));

    assertThat(created.ledgerId()).isEqualTo("general_ledger_id");
    assertThat(as(() -> accounts.get(created.accountId(), Set.of(Include.LEDGER))).ledger())
        .isNotNull();
  }

  @Test
  void theNameDefaultsToTheOrganisationElseFirstAndLastName() {
    assertThat(as(() -> accounts.create(fresh(person, "USD", "3000000001"))).name())
        .isEqualTo("Ann Bello");
    assertThat(as(() -> accounts.create(fresh(organisation, "USD", "3000000002"))).name())
        .isEqualTo("Acme Ltd");
  }

  // D-10
  @Test
  void aNumberIsUniqueInTheTenantAndADuplicateLeavesNoBalanceBehind() {
    as(() -> accounts.create(fresh(person, "USD", "4000000001")));
    long before = balanceCount();

    assertCode(() -> accounts.create(fresh(person, "EUR", "4000000001")), ErrorCode.ACC_DUPLICATE);
    assertThat(balanceCount()).isEqualTo(before);

    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();
    TenantContext.callAs(
        other,
        () -> {
          String otherLedger = ledgers.create(new NewLedger("l", Map.of())).ledgerId();
          String otherPerson = identities.create(identity(null, "Bo", "Ade")).identityId();
          return accounts.create(
              new NewAccount(
                  null, otherLedger, otherPerson, "USD", null, "4000000001", "Bank", Map.of()));
        });
  }

  @Test
  void unknownBalancesIdentitiesAndLedgersGiveTheirNotFoundCodes() {
    assertCode(
        () -> accounts.create(onBalance("bln_missing", person, "5")), ErrorCode.BAL_NOT_FOUND);
    assertCode(() -> accounts.create(fresh("idt_missing", "USD", "5")), ErrorCode.IDT_NOT_FOUND);
    assertCode(
        () ->
            accounts.create(
                new NewAccount(null, "ldg_missing", person, "USD", null, "5", "B", Map.of())),
        ErrorCode.LGR_NOT_FOUND);
    assertThat(balanceCount()).isZero();
  }

  // RLS: another tenant's balance, identity and ledger do not exist for this tenant.
  @Test
  void anotherTenantsBalanceIdentityAndLedgerAreNotFound() {
    Balance balance = balance(ledger, "USD", person);
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();

    for (Supplier<?> call :
        List.<Supplier<?>>of(
            () -> accounts.create(onBalance(balance.balanceId(), null, "6")),
            () ->
                accounts.create(
                    new NewAccount(null, ledger, person, "USD", null, "6", "B", Map.of())),
            () -> {
              String l = ledgers.create(new NewLedger("l", Map.of())).ledgerId();
              return accounts.create(
                  new NewAccount(null, l, person, "USD", null, "6", "B", Map.of()));
            })) {
      assertThatThrownBy(() -> TenantContext.callAs(other, call::get))
          .isInstanceOfSatisfying(
              LedgerException.class, e -> assertThat(e.code().status()).isEqualTo(404));
    }
  }

  // TestCreateAccountWithExternalGenerator
  @Test
  void aMissingNumberOrBankNameComesFromTheGeneratorOutsideTheTransaction() {
    generator.answer(() -> new AccountNumberGenerator.Generated("7000000001", "Jblink Bank"));

    Account created =
        as(() ->
            accounts.create(
                new NewAccount(null, ledger, person, "USD", null, null, null, Map.of())));

    assertThat(created.number()).isEqualTo("7000000001");
    assertThat(created.bankName()).isEqualTo("Jblink Bank");
    assertThat(generator.calls.get()).isEqualTo(1);
    assertThat(generator.inTransaction).isFalse();

    Account onlyBank =
        as(() ->
            accounts.create(
                new NewAccount(null, ledger, person, "USD", null, "7000000002", null, Map.of())));
    assertThat(onlyBank.number()).isEqualTo("7000000002");
    assertThat(onlyBank.bankName()).isEqualTo("Jblink Bank");
  }

  @Test
  void aFailingGeneratorIsAccGenerationFailedAndCreatesNothing() {
    generator.answer(() -> {
      throw new IllegalStateException("generator answered 503");
    });

    assertCode(
        () ->
            accounts.create(
                new NewAccount(null, ledger, person, "USD", null, null, null, Map.of())),
        ErrorCode.ACC_GENERATION_FAILED);
    assertThat(balanceCount()).isZero();
    assertThat(query("SELECT count(*) FROM ledger.accounts WHERE tenant_id = ?", tenant))
        .containsExactly("0");
  }

  @Test
  void withoutAGeneratorANumberAndBankNameAreRequired() {
    generator.disable();

    assertCode(
        () ->
            accounts.create(new NewAccount(null, ledger, person, "USD", null, null, "B", Map.of())),
        ErrorCode.GEN_VALIDATION_ERROR);
    assertThat(balanceCount()).isZero();
  }

  // TestGetAccountByID and the include scenarios of api TestGetAccountWithIncludes
  @Test
  void getEmbedsWhatIsAskedForAndOtherTenantsGet404() {
    Account created = as(() -> accounts.create(fresh(organisation, "USD", "8000000001")));

    Account bare = as(() -> accounts.get(created.accountId(), Set.of()));
    assertThat(bare.balance()).isNull();
    assertThat(bare.identity()).isNull();
    assertThat(bare.ledger()).isNull();
    assertThat(bare.createdAt()).isNotNull();

    Account full =
        as(() ->
            accounts.get(
                created.accountId(), Set.of(Include.BALANCE, Include.IDENTITY, Include.LEDGER)));
    assertThat(full.balance()).isNotNull();
    assertThat(full.balance().balanceId()).isEqualTo(created.balanceId());
    assertThat(full.identity()).isNotNull();
    assertThat(full.identity().organizationName()).isEqualTo("Acme Ltd");
    assertThat(full.ledger()).isNotNull();
    assertThat(full.ledger().ledgerId()).isEqualTo(ledger);

    assertCode(() -> accounts.get("acc_missing", Set.of()), ErrorCode.ACC_NOT_FOUND);
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();
    assertThatThrownBy(
            () -> TenantContext.callAs(other, () -> accounts.get(created.accountId(), Set.of())))
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.ACC_NOT_FOUND));
  }

  // TestGetAllAccounts, api TestFilterAccounts
  @Test
  void listFiltersPagesAndCounts() {
    Account first = as(() -> accounts.create(fresh(person, "USD", "9000000001")));
    as(() -> accounts.create(fresh(person, "EUR", "9000000002")));

    FilteredPage<Account> usd =
        as(() ->
            accounts.list(
                new FilterQuery(
                    List.of(FilterCondition.of("currency", FilterOperator.EQ, "USD")),
                    LogicalOperator.AND,
                    10,
                    0,
                    null,
                    SortOrder.DESC,
                    true)));
    assertThat(usd.data()).extracting(Account::accountId).containsExactly(first.accountId());
    assertThat(usd.totalCount()).isEqualTo(1);

    FilteredPage<Account> byLedger =
        as(() ->
            accounts.list(
                new FilterQuery(
                    List.of(FilterCondition.of("ledger_id", FilterOperator.EQ, ledger)),
                    LogicalOperator.AND,
                    1,
                    0,
                    null,
                    SortOrder.DESC,
                    false)));
    assertThat(byLedger.data()).hasSize(1);
    assertThat(byLedger.totalCount()).isNull();
  }

  private NewAccount fresh(String identityId, String currency, String number) {
    return new NewAccount(null, ledger, identityId, currency, null, number, "Test Bank", Map.of());
  }

  private static NewAccount onBalance(
      String balanceId, @Nullable String identityId, String number) {
    return new NewAccount(balanceId, null, identityId, null, null, number, "Test Bank", Map.of());
  }

  private Balance balance(String ledgerId, String currency, @Nullable String identityId) {
    return as(() ->
        balances.create(
            new NewBalance(ledgerId, currency, identityId, null, null, false, "FIFO", Map.of())));
  }

  private long balanceCount() {
    return Long.parseLong(
        query(
                "SELECT count(*) FROM ledger.balances WHERE tenant_id = ? AND indicator IS NULL",
                tenant)
            .getFirst());
  }

  private static IdentityFields identity(
      @Nullable String organisation, @Nullable String first, @Nullable String last) {
    return new IdentityFields(
        organisation == null ? "individual" : "organization",
        first,
        last,
        null,
        null,
        null,
        null,
        null,
        organisation,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private void assertCode(Supplier<?> call, ErrorCode code) {
    assertThatThrownBy(() -> TenantContext.callAs(tenant, call::get))
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private static List<String> query(String sql, String... args) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      try (ResultSet rs = ps.executeQuery()) {
        List<String> rows = new ArrayList<>();
        while (rs.next()) {
          rows.add(rs.getString(1));
        }
        return rows;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  /** A generator whose answer each test sets; {@link #disable()} makes it act as absent. */
  static class StubGenerator implements AccountNumberGenerator {
    final AtomicInteger calls = new AtomicInteger();
    volatile boolean inTransaction;
    volatile boolean enabled = true;
    volatile Supplier<Generated> answer =
        () -> {
          throw new AssertionError("the generator was not expected to be called");
        };

    void answer(Supplier<Generated> next) {
      answer = next;
    }

    void disable() {
      enabled = false;
    }

    void reset() {
      calls.set(0);
      inTransaction = false;
      enabled = true;
      answer =
          () -> {
            throw new AssertionError("the generator was not expected to be called");
          };
    }

    @Override
    public boolean enabled() {
      return enabled;
    }

    @Override
    public Generated generate() {
      calls.incrementAndGet();
      inTransaction = TransactionSynchronizationManager.isActualTransactionActive();
      if (!enabled) {
        throw new AssertionError("disabled");
      }
      return answer.get();
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Generator {
    @Bean
    StubGenerator stubGenerator() {
      return new StubGenerator();
    }
  }
}
