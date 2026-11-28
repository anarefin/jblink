package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ForbiddenException;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.CreatedTenant;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.service.model.TenantPatch;
import com.jblink.ledger.service.model.TenantStatus;
import com.jblink.ledger.service.model.WebhookTarget;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;

/** 07 §1, 02 §2.1, §2.2, §4, A-14, D-8, ID-1, ID-3, 07 §11 against PostgreSQL. */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.at-rest-encryption-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class TenantServiceIT {

  @Autowired TenantService tenants;

  @Test
  void createIssuesAUuidV7IdAndAMasterKeyAndSeedsTheGeneralLedger() {
    CreatedTenant created = tenants.create(NewTenant.named("Acme", null));
    String id = created.tenant().tenantId();

    assertThat(id)
        .matches("tnt_[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    assertThat(created.tenant().name()).isEqualTo("Acme");
    assertThat(created.tenant().status()).isEqualTo(TenantStatus.ACTIVE);
    assertThat(created.tenant().createdAt()).isNotNull();
    assertThat(created.masterKey()).matches("mk_" + id + "_[A-Za-z0-9_-]{43}");
    String secret = created.masterKey().substring(("mk_" + id + "_").length());

    String hash = single("SELECT master_key_hash FROM ledger.tenants WHERE tenant_id = ?", id);
    assertThat(hash).startsWith("$2").doesNotContain(secret);
    assertThat(
            rows(
                "SELECT ledger_id || '|' || name || '|' || tenant_id FROM ledger.ledgers"
                    + " WHERE tenant_id = ?",
                id))
        .containsExactly("general_ledger_id:" + id + "|General Ledger|" + id);
  }

  @Test
  void aSuppliedMasterKeySecretIsUsed() {
    String secret = "supplied-" + UUID.randomUUID();
    CreatedTenant created = tenants.create(NewTenant.named("Supplied", secret));

    assertThat(created.masterKey()).isEqualTo("mk_" + created.tenant().tenantId() + "_" + secret);
    assertThat(tenants.authenticateMasterKey(created.masterKey()))
        .isEqualTo(created.tenant().tenantId());
  }

  @Test
  void aWeakOrOverlongSuppliedMasterKeyIsRejected() {
    assertCode(
        () -> tenants.create(NewTenant.named("Weak", "short")),
        ValidationException.class,
        ErrorCode.GEN_VALIDATION_ERROR);
    assertCode(
        () -> tenants.create(NewTenant.named("Long", "x".repeat(73))),
        ValidationException.class,
        ErrorCode.GEN_VALIDATION_ERROR);
  }

  @Test
  void masterKeyAuthenticationRefusesBadKeysAndSuspendedTenants() {
    CreatedTenant created = tenants.create(NewTenant.named("Auth", null));
    String id = created.tenant().tenantId();

    assertThat(tenants.authenticateMasterKey(created.masterKey())).isEqualTo(id);
    for (String bad :
        List.of(
            created.masterKey() + "x",
            "mk_tnt_" + UUID.randomUUID() + "_whatever-secret",
            "not-a-master-key",
            "mk_" + id + "_")) {
      assertCode(
          () -> tenants.authenticateMasterKey(bad),
          UnauthorizedException.class,
          ErrorCode.AUTH_INVALID_API_KEY);
    }

    tenants.update(id, new TenantPatch(TenantStatus.SUSPENDED, null, null, null, null));
    assertCode(
        () -> tenants.authenticateMasterKey(created.masterKey()),
        ForbiddenException.class,
        ErrorCode.TENANT_SUSPENDED);
  }

  @Test
  void rotationInvalidatesTheOldKey() {
    CreatedTenant created = tenants.create(NewTenant.named("Rotate", null));
    String id = created.tenant().tenantId();

    String rotated = tenants.rotateMasterKey(id);

    assertThat(rotated).startsWith("mk_" + id + "_").isNotEqualTo(created.masterKey());
    assertThat(tenants.authenticateMasterKey(rotated)).isEqualTo(id);
    assertCode(
        () -> tenants.authenticateMasterKey(created.masterKey()),
        UnauthorizedException.class,
        ErrorCode.AUTH_INVALID_API_KEY);
  }

  @Test
  void webhookSettingsAreUpdatedAndTheSecretIsEncryptedAtRest() {
    CreatedTenant created =
        tenants.create(
            new NewTenant(
                "Hooks",
                null,
                "https://example.test/hook",
                "whsec_plain_1",
                Map.of("X-Env", "test"),
                Map.of("enable_queued_checks", true)));
    String id = created.tenant().tenantId();

    assertThat(created.tenant().webhookSecretSet()).isTrue();
    assertThat(single("SELECT webhook_secret FROM ledger.tenants WHERE tenant_id = ?", id))
        .startsWith("v1:")
        .doesNotContain("whsec_plain_1");

    Tenant updated =
        tenants.update(
            id,
            new TenantPatch(
                null, "https://example.test/v2", "whsec_plain_2", Map.of(), Map.of("x", 1)));

    assertThat(updated.webhookUrl()).isEqualTo("https://example.test/v2");
    assertThat(updated.webhookHeaders()).isEmpty();
    assertThat(updated.settings()).containsEntry("x", 1);
    assertThat(updated.status()).isEqualTo(TenantStatus.ACTIVE);
    assertThat(single("SELECT webhook_secret FROM ledger.tenants WHERE tenant_id = ?", id))
        .doesNotContain("whsec_plain_2");

    Tenant cleared = tenants.update(id, new TenantPatch(null, "", "", null, null));
    assertThat(cleared.webhookUrl()).isNull();
    assertThat(cleared.webhookSecretSet()).isFalse();
    assertThat(tenants.get(id)).isEqualTo(cleared);
  }

  // Ticket 26: delivery reads the tenant's own URL, headers and decrypted secret; a tenant without
  // a URL has no target, and the target never prints its secret.
  @Test
  void theWebhookTargetCarriesTheDecryptedSecretOfThatTenantOnly() {
    String a =
        tenants
            .create(
                new NewTenant(
                    "A", null, "https://a.test/hook", "whsec_a", Map.of("X-Env", "a"), Map.of()))
            .tenant()
            .tenantId();
    String b =
        tenants
            .create(new NewTenant("B", null, "https://b.test/hook", null, Map.of(), Map.of()))
            .tenant()
            .tenantId();
    String none = tenants.create(NewTenant.named("None", null)).tenant().tenantId();

    WebhookTarget target = tenants.webhookTarget(a).orElseThrow();
    assertThat(target.url()).isEqualTo("https://a.test/hook");
    assertThat(target.secret()).isEqualTo("whsec_a");
    assertThat(target.headers()).containsExactly(Map.entry("X-Env", "a"));
    assertThat(target.toString()).doesNotContain("whsec_a");
    assertThat(tenants.webhookTarget(b).orElseThrow().secret()).isNull();
    assertThat(tenants.webhookTarget(none)).isEmpty();
    assertThat(tenants.webhookTarget("ten_missing")).isEmpty();
  }

  // Ticket 27: hooks are signed with the tenant secret (07 §9), with or without a webhook_url.
  @Test
  void theSigningSecretIsTheDecryptedWebhookSecretEvenWithoutAUrl() {
    String urlless =
        tenants
            .create(new NewTenant("Signs", null, null, "whsec_hooks", Map.of(), Map.of()))
            .tenant()
            .tenantId();
    String unsigned = tenants.create(NewTenant.named("Unsigned", null)).tenant().tenantId();

    assertThat(tenants.signingSecret(urlless)).contains("whsec_hooks");
    assertThat(tenants.signingSecret(unsigned)).isEmpty();
    assertThat(tenants.signingSecret("ten_missing")).isEmpty();
  }

  @Test
  void listShowsNewestFirstAndUnknownTenantsAreNotFound() {
    Tenant first = tenants.create(NewTenant.named("First", null)).tenant();
    Tenant second = tenants.create(NewTenant.named("Second", null)).tenant();

    List<String> ids = tenants.list(100, 0).stream().map(Tenant::tenantId).toList();
    assertThat(ids).containsSubsequence(second.tenantId(), first.tenantId());
    assertThat(tenants.list(1, 0)).hasSize(1);

    String unknown = "tnt_" + UUID.randomUUID();
    assertCode(() -> tenants.get(unknown), NotFoundException.class, ErrorCode.TENANT_NOT_FOUND);
    assertCode(
        () -> tenants.update(unknown, new TenantPatch(TenantStatus.ACTIVE, null, null, null, null)),
        NotFoundException.class,
        ErrorCode.TENANT_NOT_FOUND);
    assertCode(
        () -> tenants.rotateMasterKey(unknown),
        NotFoundException.class,
        ErrorCode.TENANT_NOT_FOUND);
  }

  @Test
  void bootstrapDoesNothingOnceATenantExists() {
    tenants.create(NewTenant.named("Existing", null));

    assertThat(tenants.bootstrapDefaultTenant("default", "bootstrap-secret-0001")).isEmpty();
  }

  @Test
  void adminActionsAreAuditedWithoutKeysOrSecrets(CapturedOutput output) {
    CreatedTenant created =
        tenants.create(new NewTenant("Audited", null, null, "whsec_audit_me", Map.of(), Map.of()));
    String id = created.tenant().tenantId();
    String rotated = tenants.rotateMasterKey(id);
    tenants.update(id, new TenantPatch(TenantStatus.SUSPENDED, null, null, null, null));

    assertThat(output.getAll())
        .contains("audit event=tenant_created tenant_id=" + id)
        .contains("audit event=tenant_master_key_rotated tenant_id=" + id)
        .contains("audit event=tenant_updated tenant_id=" + id)
        .doesNotContain(created.masterKey())
        .doesNotContain(rotated)
        .doesNotContain("whsec_audit_me");
  }

  private static <E extends LedgerException> void assertCode(
      Runnable call, Class<E> type, ErrorCode code) {
    E e = catchThrowableOfType(type, call::run);
    assertThat(e).as("expected %s", code).isNotNull();
    assertThat(e.code()).isEqualTo(code);
  }

  private static String single(String sql, String arg) {
    List<String> rows = rows(sql, arg);
    assertThat(rows).hasSize(1);
    return rows.getFirst();
  }

  private static List<String> rows(String sql, String arg) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, arg);
      try (ResultSet rs = ps.executeQuery()) {
        List<String> out = new ArrayList<>();
        while (rs.next()) {
          out.add(rs.getString(1));
        }
        return out;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
