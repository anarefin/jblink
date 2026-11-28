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
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.IdentityService;
import com.jblink.ledger.service.IdentityService.Mode;
import com.jblink.ledger.service.MetadataService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.WebhookBodies;
import com.jblink.ledger.service.model.Identity;
import com.jblink.ledger.service.model.IdentityFields;
import com.jblink.ledger.service.model.MetadataUpdated;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;

/**
 * 05 §7, 07 §8, 08 §7 against PostgreSQL. Ports Jblink {@code identity_test.go} (same scenario
 * names in the comments) and the tokenization parts of {@code
 * api/identity_tokenization_api_test.go}.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.tokenization.local-secret=" + IdentityServiceIT.SECRET
    })
@Import({LedgerContainersConfiguration.class, IdentityServiceIT.Events.class})
class IdentityServiceIT {

  static final String SECRET = "12345678901234567890123456789012";

  @Autowired IdentityService identities;
  @Autowired BalanceService balances;
  @Autowired MetadataService metadata;
  @Autowired TenantService tenants;
  @Autowired Events events;
  @Autowired WebhookBodies webhooks;

  String tenant;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("identities", null)).tenant().tenantId();
  }

  // TestCreateIdentity, TestGetIdentity
  @Test
  void createThenGet() {
    Identity created = as(() -> identities.create(person("John", "Doe", Map.of("k", "v"))));

    assertThat(created.identityId()).startsWith("idt_");
    assertThat(created.firstName()).isEqualTo("John");
    assertThat(created.dob()).isEqualTo(LocalDate.of(1990, 1, 2));
    assertThat(created.metaData()).containsEntry("k", "v");
    assertThat(as(() -> identities.get(created.identityId()))).isEqualTo(created);
    assertThat(outbox(created.identityId()))
        .singleElement()
        .satisfies(row -> {
          assertThat(row).contains("identity.created").contains(created.identityId());
          assertThat(row).doesNotContain("John");
        });
  }

  // 08 §1 (ticket 26): the identity.created and identity.metadata.updated bodies carry the identity
  // as stored, so a tokenized field is sent as its token.
  @Test
  void identityWebhooksRenderTheStoredIdentity() {
    String id = as(() -> identities.create(person("John", "Doe", Map.of()))).identityId();
    tokenize(id, "first_name");

    String created =
        as(() -> webhooks.render(Map.of("event", "identity.created", "identity_id", id)));
    assertThat(created)
        .contains("\"event\":\"identity.created\"")
        .contains("\"identity_id\":\"" + id + "\"")
        .contains("\"last_name\":\"Doe\"")
        .contains("FPT:")
        .doesNotContain("John");

    as(() -> metadata.update(id, Map.of("tier", "gold")));
    List<String> rows =
        query(
            "SELECT payload::text FROM ledger.outbox_events WHERE tenant_id = ?"
                + " AND aggregate_id = ? AND payload->>'event' = 'identity.metadata.updated'",
            tenant,
            id);
    assertThat(rows).hasSize(1);
    String updated =
        as(() ->
            webhooks.render(
                Map.of(
                    "event",
                    "identity.metadata.updated",
                    "entity",
                    "identity",
                    "entity_id",
                    id,
                    "meta_data",
                    Map.of("tier", "gold"))));
    assertThat(updated).contains("\"identity_id\":\"" + id + "\"").contains("gold");
  }

  @Test
  void anOrganisationNeedsNoPersonalName() {
    Identity org = as(() -> identities.create(fields(null, null, "Acme Ltd", null, Map.of())));

    assertThat(org.firstName()).isNull();
    assertThat(org.organizationName()).isEqualTo("Acme Ltd");
  }

  @Test
  void aClientCannotClaimTokenizedFieldsOnCreate() {
    Identity created =
        as(() ->
            identities.create(
                person("A", "B", Map.of("tokenized_fields", Map.of("first_name", true)))));

    assertThat(created.metaData()).doesNotContainKey("tokenized_fields");
    assertThat(as(() -> identities.tokenizedFields(created.identityId()))).isEmpty();
  }

  @Test
  void anUnknownIdentityIs404AndInvisibleToOtherTenants() {
    Identity mine = as(() -> identities.create(person("A", "B", Map.of())));
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();

    assertCode(() -> identities.get("idt_missing"), ErrorCode.IDT_NOT_FOUND);
    assertCode(
        () -> TenantContext.callAs(other, () -> identities.get(mine.identityId())),
        ErrorCode.IDT_NOT_FOUND);
    assertCode(
        () ->
            TenantContext.callAs(
                other,
                () -> {
                  identities.delete(mine.identityId());
                  return null;
                }),
        ErrorCode.IDT_NOT_FOUND);
  }

  // TestUpdateIdentity
  @Test
  void updateSetsTheSentFieldsAndMergesMetaData() {
    Identity created = as(() -> identities.create(person("John", "Doe", Map.of("a", 1))));

    as(() -> {
      identities.update(created.identityId(), fields("Jane", null, null, "", Map.of("b", 2)));
      return null;
    });

    Identity updated = as(() -> identities.get(created.identityId()));
    assertThat(updated.firstName()).isEqualTo("Jane");
    assertThat(updated.lastName()).isEqualTo("Doe");
    assertThat(updated.metaData()).containsEntry("a", 1).containsEntry("b", 2);
  }

  @Test
  void anUpdateWithNothingInItIs400AndAnUnknownIdentity404() {
    Identity created = as(() -> identities.create(person("John", "Doe", Map.of())));

    assertCode(
        () -> {
          identities.update(created.identityId(), fields(null, null, null, null, null));
          return null;
        },
        ErrorCode.GEN_BAD_REQUEST);
    assertCode(
        () -> {
          identities.update("idt_missing", fields("x", null, null, null, null));
          return null;
        },
        ErrorCode.IDT_NOT_FOUND);
  }

  // TestGetAllIdentities
  @Test
  void listFiltersPagesAndCounts() {
    Identity a = as(() -> identities.create(fields("Ann", "A", null, "corporate", Map.of())));
    as(() -> identities.create(fields("Bob", "B", null, "individual", Map.of())));

    var page =
        as(() ->
            identities.list(
                new FilterQuery(
                    List.of(FilterCondition.of("category", FilterOperator.EQ, "corporate")),
                    LogicalOperator.AND,
                    10,
                    0,
                    null,
                    SortOrder.DESC,
                    true)));

    assertThat(page.data()).containsExactly(a);
    assertThat(page.totalCount()).isEqualTo(1);
    assertThat(as(() -> identities.list(FilterQuery.page(10, 0))).data()).hasSize(2);
  }

  // TestDeleteIdentity; 08 §7
  @Test
  void deleteIsHardAndBlockedWhileABalanceReferencesIt() {
    Identity used = as(() -> identities.create(person("A", "B", Map.of())));
    Identity unused = as(() -> identities.create(person("C", "D", Map.of())));
    as(() -> balances.create(balanceFor(used.identityId())));

    assertCode(
        () -> {
          identities.delete(used.identityId());
          return null;
        },
        ErrorCode.GEN_CONFLICT);
    as(() -> {
      identities.delete(unused.identityId());
      return null;
    });
    assertCode(() -> identities.get(unused.identityId()), ErrorCode.IDT_NOT_FOUND);
    assertThat(as(() -> identities.get(used.identityId()))).isNotNull();
  }

  @Test
  void aBalanceCannotNameAnotherTenantsIdentity() {
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();
    Identity foreign =
        TenantContext.callAs(other, () -> identities.create(person("A", "B", Map.of())));

    assertCode(() -> balances.create(balanceFor(foreign.identityId())), ErrorCode.GEN_BAD_REQUEST);
  }

  // TestTokenizeIdentityField_Success, TestDetokenizeIdentityField
  @Test
  void aTokenizedFieldIsStoredAsAFormatPreservingTokenAndDetokenizes() {
    Identity created = as(() -> identities.create(person("John", "Doe", Map.of())));

    as(() -> {
      identities.tokenize(created.identityId(), List.of("first_name"), Mode.FORMAT_PRESERVING);
      return null;
    });

    Identity stored = as(() -> identities.get(created.identityId()));
    assertThat(stored.firstName()).startsWith("FPT:").doesNotContain("John");
    assertThat(stored.firstName().substring(4, 8)).matches("[A-Z][a-z]{3}");
    assertThat(stored.lastName()).isEqualTo("Doe");
    assertThat(stored.metaData()).containsEntry("tokenized_fields", Map.of("first_name", true));
    assertThat(as(() -> identities.tokenizedFields(created.identityId())))
        .containsExactly("first_name");
    assertThat(as(() -> identities.detokenize(created.identityId(), List.of("firstName"), "p")))
        .containsExactly(Map.entry("firstName", "John"));
  }

  @Test
  void standardModeStoresTheBareAesGcmToken() {
    Identity created = as(() -> identities.create(person("John", "Doe", Map.of())));

    as(() -> {
      identities.tokenize(created.identityId(), List.of("email_address"), Mode.STANDARD);
      return null;
    });

    String token = as(() -> identities.get(created.identityId())).emailAddress();
    assertThat(token).doesNotStartWith("FPT:").matches("[A-Za-z0-9+/=]+");
    assertThat(as(() -> identities.detokenize(created.identityId(), List.of(), "p")))
        .containsExactly(Map.entry("email_address", "john@example.com"));
  }

  // TestTokenizeIdentityField_InvalidField, _AlreadyTokenized, TestDetokenizeIdentityField_
  // NotTokenized
  @Test
  void tokenizationErrorsUseTheIdtCodes() {
    Identity created = as(() -> identities.create(person("John", "Doe", Map.of())));
    String id = created.identityId();

    assertCode(() -> tokenize(id, "category"), ErrorCode.IDT_FIELD_NOT_TOKENIZABLE);
    assertCode(() -> tokenize("idt_missing", "first_name"), ErrorCode.IDT_NOT_FOUND);
    tokenize(id, "first_name");
    assertCode(() -> tokenize(id, "first_name"), ErrorCode.IDT_FIELD_ALREADY_TOKENIZED);
    assertCode(
        () -> identities.detokenize(id, List.of("last_name"), "p"),
        ErrorCode.IDT_FIELD_NOT_TOKENIZED);
  }

  // TestTokenizeIdentity_Success; a batch is all or nothing
  @Test
  void aBatchTokenizesEveryFieldOrNone() {
    String id = as(() -> identities.create(person("John", "Doe", Map.of()))).identityId();

    assertCode(
        () -> {
          identities.tokenize(id, List.of("last_name", "category"), Mode.FORMAT_PRESERVING);
          return null;
        },
        ErrorCode.IDT_FIELD_NOT_TOKENIZABLE);
    assertThat(as(() -> identities.tokenizedFields(id))).isEmpty();

    as(() -> {
      identities.tokenize(
          id, List.of("first_name", "last_name", "phone_number"), Mode.FORMAT_PRESERVING);
      return null;
    });
    assertThat(as(() -> identities.tokenizedFields(id)))
        .containsExactlyInAnyOrder("first_name", "last_name", "phone_number");
    // TestDetokenizeIdentity: an empty list means every tokenized field.
    assertThat(as(() -> identities.detokenize(id, List.of(), "p")))
        .containsOnly(
            Map.entry("first_name", "John"),
            Map.entry("last_name", "Doe"),
            Map.entry("phone_number", "+2348012345678"));
  }

  // TestUpdateIdentityMetadataKeepsTokenizedFields, TestPutIdentityCannotChangeTokenizedFields
  @Test
  void neitherAnUpdateNorTheMetadataEndpointCanChangeTheTokenizationRecord() {
    String id = as(() -> identities.create(person("John", "Doe", Map.of()))).identityId();
    tokenize(id, "first_name");

    as(() -> {
      identities.update(
          id,
          fields(
              null,
              null,
              null,
              null,
              Map.of("tier", "gold", "tokenized_fields", Map.of("last_name", true))));
      return metadata.update(id, Map.of("region", "EU", "tokenized_fields", Map.of()));
    });

    Identity stored = as(() -> identities.get(id));
    assertThat(stored.metaData())
        .containsEntry("tier", "gold")
        .containsEntry("region", "EU")
        .containsEntry("tokenized_fields", Map.of("first_name", true));
  }

  @Test
  void aNewValueForATokenizedFieldIsTokenizedAgain() {
    String id = as(() -> identities.create(person("John", "Doe", Map.of()))).identityId();
    tokenize(id, "first_name");

    as(() -> {
      identities.update(id, fields("Jonathan", null, null, null, null));
      return null;
    });

    assertThat(as(() -> identities.get(id)).firstName()).startsWith("FPT:").doesNotContain("Jon");
    assertThat(as(() -> identities.detokenize(id, List.of("first_name"), "p")))
        .containsEntry("first_name", "Jonathan");
  }

  // ID-4, 05 §9
  @Test
  void theMetadataEndpointResolvesIdentitiesAndPublishesTheUpdate() {
    String id = as(() -> identities.create(person("John", "Doe", Map.of()))).identityId();
    events.metadata.clear();

    Map<String, Object> merged = as(() -> metadata.update(id, Map.of("tier", "gold")));

    assertThat(merged).containsEntry("tier", "gold");
    assertThat(events.metadata)
        .singleElement()
        .satisfies(e -> {
          assertThat(e.eventName()).isEqualTo("identity.metadata.updated");
          assertThat(e.entityId()).isEqualTo(id);
        });
  }

  // 07 §3: each tenant has its own data key.
  @Test
  void eachTenantGetsItsOwnWrappedDataKey() {
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();
    String mine = as(() -> identities.create(person("John", "Doe", Map.of()))).identityId();
    String theirs =
        TenantContext.callAs(other, () -> identities.create(person("John", "Doe", Map.of())))
            .identityId();
    tokenize(mine, "first_name");
    TenantContext.callAs(
        other,
        () -> {
          identities.tokenize(theirs, List.of("first_name"), Mode.FORMAT_PRESERVING);
          return null;
        });

    String refA = keyRef(tenant);
    String refB = keyRef(other);
    assertThat(refA).startsWith("local:v1:");
    assertThat(refB).startsWith("local:v1:").isNotEqualTo(refA);
    // Same plaintext, different keys: the visible parts differ.
    assertThat(as(() -> identities.get(mine)).firstName())
        .isNotEqualTo(TenantContext.callAs(other, () -> identities.get(theirs)).firstName());
  }

  // 07 §3: a token of tenant A copied into tenant B's row does not open under B's key.
  @Test
  void aTokenFromAnotherTenantDoesNotDetokenize() throws SQLException {
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();
    String mine = as(() -> identities.create(person("John", "Doe", Map.of()))).identityId();
    String theirs =
        TenantContext.callAs(other, () -> identities.create(person("X", "Y", Map.of())))
            .identityId();
    tokenize(mine, "first_name");
    TenantContext.callAs(
        other,
        () -> {
          identities.tokenize(theirs, List.of("first_name"), Mode.FORMAT_PRESERVING);
          return null;
        });
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "UPDATE ledger.identity SET first_name ="
                    + " (SELECT first_name FROM ledger.identity WHERE identity_id = ?)"
                    + " WHERE identity_id = ?")) {
      ps.setString(1, mine);
      ps.setString(2, theirs);
      ps.executeUpdate();
    }

    assertThatThrownBy(() ->
            TenantContext.callAs(
                other, () -> identities.detokenize(theirs, List.of("first_name"), "p")))
        .isInstanceOf(LedgerException.class)
        .satisfies(e -> assertThat(((LedgerException) e).code()).isEqualTo(ErrorCode.GEN_INTERNAL))
        .hasMessageNotContaining("John");
  }

  private @Nullable Void tokenize(String id, String field) {
    return as(() -> {
      identities.tokenize(id, List.of(field), Mode.FORMAT_PRESERVING);
      return null;
    });
  }

  private static IdentityFields person(String first, String last, Map<String, Object> meta) {
    return new IdentityFields(
        "individual",
        first,
        last,
        null,
        "male",
        "john@example.com",
        "+2348012345678",
        "NG",
        null,
        "individual",
        "1 Main St",
        "NG",
        "Lagos",
        "100001",
        "Lagos",
        LocalDate.of(1990, 1, 2),
        meta);
  }

  private static IdentityFields fields(
      @Nullable String first,
      @Nullable String last,
      @Nullable String organization,
      @Nullable String category,
      @Nullable Map<String, Object> meta) {
    return new IdentityFields(
        null,
        first,
        last,
        null,
        null,
        null,
        null,
        null,
        organization,
        category,
        null,
        null,
        null,
        null,
        null,
        null,
        meta);
  }

  private static NewBalance balanceFor(String identityId) {
    return new NewBalance(
        "general_ledger_id", "USD", identityId, null, null, false, "FIFO", Map.of());
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private void assertCode(Supplier<?> call, ErrorCode code) {
    assertThatThrownBy(() -> TenantContext.callAs(tenant, call::get))
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private List<String> outbox(String identityId) {
    return query(
        "SELECT event_type || ' ' || aggregate_type || ' ' || payload::text"
            + " FROM ledger.outbox_events WHERE tenant_id = ? AND aggregate_id = ?"
            // Search-index events (ticket 33) are covered by SearchIndexEventsIT.
            + " AND event_type <> 'INDEX'",
        tenant,
        identityId);
  }

  private static String keyRef(String tenantId) {
    return query("SELECT tokenization_key_ref FROM ledger.tenants WHERE tenant_id = ?", tenantId)
        .getFirst();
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

  /** Records {@link MetadataUpdated} events. */
  @TestConfiguration(proxyBeanMethods = false)
  static class Events {
    final List<MetadataUpdated> metadata = new CopyOnWriteArrayList<>();

    @EventListener
    void on(MetadataUpdated event) {
      metadata.add(event);
    }
  }
}
