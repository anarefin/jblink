package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.ApiKeyService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.ApiKey;
import com.jblink.ledger.service.model.ApiKeyRevoked;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.service.model.CreatedApiKey;
import com.jblink.ledger.service.model.NewApiKey;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.VerifiedApiKey;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.bcrypt.BCrypt;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

/**
 * 07 §4.3, 02 §2.11, 01 §3.8 against PostgreSQL. Ports Jblink {@code database/api_key_test.go} and
 * {@code api/apikeys_test.go TestResolveAPIKeyOwner}.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
@RecordApplicationEvents
class ApiKeyServiceIT {

  static final Caller MASTER = new Caller.MasterKey();
  static final Instant TOMORROW = Instant.now().plus(1, ChronoUnit.DAYS);
  static final Instant NEXT_WEEK = Instant.now().plus(7, ChronoUnit.DAYS);

  @Autowired ApiKeyService apiKeys;
  @Autowired TenantService tenants;
  @Autowired ApplicationEvents events;

  String tenant;
  String owner;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("keys", null)).tenant().tenantId();
    owner = "owner_" + UUID.randomUUID();
  }

  // TestCreateAPIKey_Success
  @Test
  void createReturnsThePlaintextOnceAndStoresOnlyItsPrefixAndBcryptHash() {
    CreatedApiKey created = create(MASTER, owner, List.of("ledgers:read"), TOMORROW);

    assertThat(created.apiKey().apiKeyId())
        .matches("api_key_[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    assertThat(created.key()).matches("[A-Za-z0-9_-]{43}");
    assertThat(created.apiKey().ownerId()).isEqualTo(owner);
    assertThat(created.apiKey().scopes()).containsExactly("ledgers:read");
    assertThat(created.apiKey().revoked()).isFalse();
    assertThat(created.apiKey().createdAt()).isNotNull();

    List<String> row =
        superuserRow(
            "SELECT key_prefix, key_hash, tenant_id FROM ledger.api_keys WHERE api_key_id = ?",
            created.apiKey().apiKeyId());
    assertThat(row.get(0)).isEqualTo(created.key().substring(0, 16));
    assertThat(row.get(1)).startsWith("$2a$10$").doesNotContain(created.key());
    assertThat(BCrypt.checkpw(created.key(), row.get(1))).isTrue();
    assertThat(row.get(2)).isEqualTo(tenant);
  }

  // TestGetAPIKey_Success
  @Test
  void verifyFindsTheKeyAndItsTenantBeforeTheTenantIsKnown() {
    CreatedApiKey created = create(MASTER, owner, List.of("ledgers:read", "balances:*"), TOMORROW);

    VerifiedApiKey verified = apiKeys.verify(created.key());

    assertThat(verified.apiKeyId()).isEqualTo(created.apiKey().apiKeyId());
    assertThat(verified.tenantId()).isEqualTo(tenant);
    assertThat(verified.ownerId()).isEqualTo(owner);
    assertThat(verified.scopes()).containsExactly("ledgers:read", "balances:*");
    assertThat(verified.keyPrefix()).isEqualTo(created.key().substring(0, 16));
  }

  // TestGetAPIKey_NotFound
  @Test
  void unknownOrWrongKeysAreInvalid() {
    CreatedApiKey created = create(MASTER, owner, List.of("ledgers:read"), TOMORROW);
    String sameKeyWrongTail = created.key().substring(0, 16) + "x".repeat(27);

    assertThat(failure(() -> apiKeys.verify("nope-" + UUID.randomUUID())).code())
        .isEqualTo(ErrorCode.AUTH_INVALID_API_KEY);
    assertThat(failure(() -> apiKeys.verify(sameKeyWrongTail)).code())
        .isEqualTo(ErrorCode.AUTH_INVALID_API_KEY);
  }

  @Test
  void expiredKeysAreExpiredAndRevokedKeysInvalid() {
    CreatedApiKey expired = create(MASTER, owner, List.of("ledgers:read"), TOMORROW);
    superuserRow(
        "UPDATE ledger.api_keys SET expires_at = now() - interval '1 minute'"
            + " WHERE api_key_id = ? RETURNING api_key_id",
        expired.apiKey().apiKeyId());
    CreatedApiKey revoked = create(MASTER, owner, List.of("ledgers:read"), TOMORROW);
    inTenant(() -> {
      apiKeys.revoke(MASTER, revoked.apiKey().apiKeyId(), owner);
      return null;
    });

    assertThat(failure(() -> apiKeys.verify(expired.key())).code())
        .isEqualTo(ErrorCode.AUTH_EXPIRED_API_KEY);
    assertThat(failure(() -> apiKeys.verify(revoked.key())).code())
        .isEqualTo(ErrorCode.AUTH_INVALID_API_KEY);
  }

  // TestListAPIKeys_Success, TestListAPIKeys_EmptyResult
  @Test
  void listReturnsTheOwnersKeysNewestFirst() {
    CreatedApiKey first = create(MASTER, owner, List.of("ledgers:read"), TOMORROW);
    CreatedApiKey second = create(MASTER, owner, List.of("balances:read"), TOMORROW);
    create(MASTER, "someone_else", List.of("ledgers:read"), TOMORROW);

    List<ApiKey> listed = inTenant(() -> apiKeys.list(MASTER, owner));

    assertThat(listed)
        .extracting(ApiKey::apiKeyId)
        .containsExactly(second.apiKey().apiKeyId(), first.apiKey().apiKeyId());
    assertThat(inTenant(() -> apiKeys.list(MASTER, "nobody"))).isEmpty();
  }

  // TestRevokeAPIKey_Success, TestRevokeAPIKey_NotFound
  @Test
  void revokeMarksTheKeyAndAnnouncesItsPrefix() {
    CreatedApiKey created = create(MASTER, owner, List.of("ledgers:read"), TOMORROW);

    inTenant(() -> {
      apiKeys.revoke(MASTER, created.apiKey().apiKeyId(), owner);
      return null;
    });

    ApiKey listed = inTenant(() -> apiKeys.list(MASTER, owner)).getFirst();
    assertThat(listed.revoked()).isTrue();
    assertThat(listed.revokedAt()).isNotNull();
    assertThat(events.stream(ApiKeyRevoked.class))
        .containsExactly(new ApiKeyRevoked(created.key().substring(0, 16)));

    LedgerException missing =
        failure(() ->
            inTenant(() -> {
              apiKeys.revoke(MASTER, "api_key_nonexistent", owner);
              return null;
            }));
    assertThat(missing.code()).isEqualTo(ErrorCode.APIKEY_NOT_FOUND);
  }

  @Test
  void anotherTenantsKeyIsNotFound() {
    CreatedApiKey created = create(MASTER, owner, List.of("ledgers:read"), TOMORROW);
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();

    LedgerException e =
        failure(() ->
            TenantContext.callAs(
                other,
                () -> {
                  apiKeys.revoke(MASTER, created.apiKey().apiKeyId(), owner);
                  return null;
                }));
    assertThat(e.code()).isEqualTo(ErrorCode.APIKEY_NOT_FOUND);
    assertThat(TenantContext.callAs(other, () -> apiKeys.list(MASTER, owner))).isEmpty();
  }

  @Test
  void recordUseStampsLastUsedAt() {
    CreatedApiKey created = create(MASTER, owner, List.of("ledgers:read"), TOMORROW);

    inTenant(() -> {
      apiKeys.recordUse(created.apiKey().apiKeyId());
      return null;
    });

    assertThat(inTenant(() -> apiKeys.list(MASTER, owner)).getFirst().lastUsedAt()).isNotNull();
  }

  // TestResolveAPIKeyOwner
  @Test
  void theMasterKeyMustNameAnOwner() {
    assertThat(failure(() -> create(MASTER, null, List.of("ledgers:read"), TOMORROW)).code())
        .isEqualTo(ErrorCode.APIKEY_OWNER_REQUIRED);
    assertThat(failure(() -> inTenant(() -> apiKeys.list(MASTER, " "))).code())
        .isEqualTo(ErrorCode.APIKEY_OWNER_REQUIRED);
    assertThat(
            failure(() ->
                    inTenant(() -> {
                      apiKeys.revoke(MASTER, "api_key_x", null);
                      return null;
                    }))
                .code())
        .isEqualTo(ErrorCode.APIKEY_OWNER_REQUIRED);
  }

  @Test
  void anApiKeyManagesItsOwnOwnerByDefault() {
    Caller key =
        new Caller.ApiKey(
            "api_key_principal", owner, List.of("ledgers:*", "api-keys:*"), NEXT_WEEK);
    CreatedApiKey created = create(key, null, List.of("ledgers:read"), TOMORROW);

    assertThat(created.apiKey().ownerId()).isEqualTo(owner);
    assertThat(inTenant(() -> apiKeys.list(key, null))).hasSize(1);
    assertThat(inTenant(() -> apiKeys.list(key, owner))).hasSize(1);
  }

  @Test
  void anApiKeyCannotManageAnotherOwner() {
    CreatedApiKey othersKey = create(MASTER, "owner_other", List.of("ledgers:read"), TOMORROW);
    Caller key = new Caller.ApiKey("api_key_principal", owner, List.of("*:*"), NEXT_WEEK);

    assertThat(failure(() -> create(key, "owner_other", List.of("ledgers:read"), TOMORROW)).code())
        .isEqualTo(ErrorCode.AUTH_CROSS_OWNER_ACCESS);
    assertThat(failure(() -> inTenant(() -> apiKeys.list(key, "owner_other"))).code())
        .isEqualTo(ErrorCode.AUTH_CROSS_OWNER_ACCESS);
    assertThat(
            failure(() ->
                    inTenant(() -> {
                      apiKeys.revoke(key, othersKey.apiKey().apiKeyId(), null);
                      return null;
                    }))
                .code())
        .isEqualTo(ErrorCode.AUTH_CROSS_OWNER_ACCESS);
    assertThat(inTenant(() -> apiKeys.list(MASTER, "owner_other")).getFirst().revoked()).isFalse();
  }

  // TestValidateGrantedScopes (through the service)
  @Test
  void anApiKeyCannotGrantScopesBroaderThanItsOwn() {
    Caller key = new Caller.ApiKey("api_key_principal", owner, List.of("ledgers:read"), NEXT_WEEK);

    assertThat(failure(() -> create(key, owner, List.of("transactions:write"), TOMORROW)).code())
        .isEqualTo(ErrorCode.AUTH_SCOPE_ESCALATION);
    assertThat(failure(() -> create(key, owner, List.of("ledgers:*"), TOMORROW)).code())
        .isEqualTo(ErrorCode.AUTH_SCOPE_ESCALATION);
    assertThat(create(key, owner, List.of("ledgers:read"), TOMORROW).apiKey().scopes())
        .containsExactly("ledgers:read");
  }

  @Test
  void theMasterKeyCanGrantAnyValidScopeButNotUnknownOnes() {
    assertThat(create(MASTER, owner, List.of("*:*"), TOMORROW).apiKey().scopes())
        .containsExactly("*:*");
    assertThat(failure(() -> create(MASTER, owner, List.of("widgets:read"), TOMORROW)).code())
        .isEqualTo(ErrorCode.APIKEY_INVALID);
  }

  // Security review: a child key never outlives its parent, and no key is born expired
  @Test
  void aChildKeyCannotOutliveTheKeyThatCreatesIt() {
    Caller key = new Caller.ApiKey("api_key_principal", owner, List.of("ledgers:read"), TOMORROW);

    assertThat(failure(() -> create(key, owner, List.of("ledgers:read"), NEXT_WEEK)).code())
        .isEqualTo(ErrorCode.GEN_VALIDATION_ERROR);
    assertThat(create(key, owner, List.of("ledgers:read"), TOMORROW).apiKey().expiresAt())
        .isEqualTo(TOMORROW.truncatedTo(ChronoUnit.MICROS));
  }

  @Test
  void noKeyIsCreatedAlreadyExpired() {
    assertThat(
            failure(() ->
                    create(MASTER, owner, List.of("ledgers:read"), Instant.now().minusSeconds(1)))
                .code())
        .isEqualTo(ErrorCode.GEN_VALIDATION_ERROR);
  }

  // 07 §11
  @Test
  void createAndRevokeAreAuditedWithoutTheKeyOrItsHash(CapturedOutput output) {
    CreatedApiKey created = create(MASTER, owner, List.of("ledgers:read"), TOMORROW);
    inTenant(() -> {
      apiKeys.revoke(MASTER, created.apiKey().apiKeyId(), owner);
      return null;
    });
    String hash =
        superuserRow(
                "SELECT key_hash FROM ledger.api_keys WHERE api_key_id = ?",
                created.apiKey().apiKeyId())
            .getFirst();

    assertThat(output.getAll())
        .contains("event=api_key_created")
        .contains("event=api_key_revoked")
        .contains(created.apiKey().apiKeyId())
        .doesNotContain(created.key())
        .doesNotContain(created.key().substring(0, 16))
        .doesNotContain(hash);
  }

  private CreatedApiKey create(
      Caller caller, @Nullable String keyOwner, List<String> scopes, Instant expiresAt) {
    return inTenant(() -> apiKeys.create(caller, new NewApiKey("k", keyOwner, scopes, expiresAt)));
  }

  private <T> T inTenant(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private static LedgerException failure(ThrowingCallable call) {
    return catchThrowableOfType(LedgerException.class, call);
  }

  private static List<String> superuserRow(String sql, String arg) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, arg);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        List<String> row = new java.util.ArrayList<>();
        for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
          row.add(rs.getString(i));
        }
        return row;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
