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
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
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

    tenants.update(id, new TenantPatch(TenantStatus.SUSPENDED, null));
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
  void settingsAreUpdatedAndTheTenantHasNoWebhookColumns() {
    CreatedTenant created =
        tenants.create(new NewTenant("Settings", null, Map.of("enable_queued_checks", true)));
    String id = created.tenant().tenantId();

    Tenant updated = tenants.update(id, new TenantPatch(null, Map.of("x", 1)));

    assertThat(updated.settings()).containsEntry("x", 1);
    assertThat(updated.status()).isEqualTo(TenantStatus.ACTIVE);
    assertThat(tenants.get(id)).isEqualTo(updated);
    // jledger ticket 03 (D-103.1): V103.1 dropped webhook_url, webhook_secret and webhook_headers.
    assertThat(
            single(
                "SELECT count(*)::text FROM information_schema.columns WHERE table_schema ="
                    + " 'ledger' AND table_name = 'tenants' AND column_name LIKE ?",
                "webhook%"))
        .isEqualTo("0");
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
        () -> tenants.update(unknown, new TenantPatch(TenantStatus.ACTIVE, null)),
        NotFoundException.class,
        ErrorCode.TENANT_NOT_FOUND);
    assertCode(
        () -> tenants.rotateMasterKey(unknown),
        NotFoundException.class,
        ErrorCode.TENANT_NOT_FOUND);
  }

  // Jledger 09 (Q11): every tenant has an IANA timezone, Asia/Dhaka unless set.
  @Test
  void aTenantDefaultsToAsiaDhakaAndKeepsAnIanaTimezone() {
    Tenant plain = tenants.create(NewTenant.named("NoZone", null)).tenant();
    Tenant zoned =
        tenants.create(new NewTenant("Zoned", null, Map.of(), "Europe/London")).tenant();

    assertThat(plain.timezone()).isEqualTo("Asia/Dhaka");
    assertThat(zoned.timezone()).isEqualTo("Europe/London");
    assertThat(tenants.get(zoned.tenantId()).timezone()).isEqualTo("Europe/London");
    assertThat(
            single(
                "SELECT timezone FROM ledger.tenants WHERE tenant_id = ?", plain.tenantId()))
        .isEqualTo("Asia/Dhaka");
  }

  @Test
  void theTimezoneIsUpdatedAndOtherFieldsStay() {
    String id =
        tenants
            .create(new NewTenant("Move", null, Map.of("x", 1)))
            .tenant()
            .tenantId();

    Tenant updated = tenants.update(id, new TenantPatch(null, null, "America/New_York"));

    assertThat(updated.timezone()).isEqualTo("America/New_York");
    assertThat(updated.settings()).containsEntry("x", 1);
    assertThat(tenants.update(id, new TenantPatch(TenantStatus.ACTIVE, null)).timezone())
        .isEqualTo("America/New_York");
  }

  @Test
  void aTimezoneThatIsNotAnIanaZoneIdIsRefused() {
    String id = tenants.create(NewTenant.named("BadZone", null)).tenant().tenantId();

    for (String bad : List.of("Mars/Olympus", "+06:00", "UTC+6", "GMT+6", "asia/dhaka", " ")) {
      assertCode(
          () -> tenants.create(new NewTenant("Bad", null, Map.of(), bad)),
          ValidationException.class,
          ErrorCode.TENANT_INVALID_TIMEZONE);
      assertCode(
          () -> tenants.update(id, new TenantPatch(null, null, bad)),
          ValidationException.class,
          ErrorCode.TENANT_INVALID_TIMEZONE);
    }
    assertThat(tenants.get(id).timezone()).isEqualTo("Asia/Dhaka");
  }

  @Test
  void bootstrapDoesNothingOnceATenantExists() {
    tenants.create(NewTenant.named("Existing", null));

    assertThat(tenants.bootstrapDefaultTenant("default", "bootstrap-secret-0001")).isEmpty();
  }

  @Test
  void adminActionsAreAuditedWithoutKeysOrSecrets(CapturedOutput output) {
    CreatedTenant created = tenants.create(NewTenant.named("Audited", null));
    String id = created.tenant().tenantId();
    String rotated = tenants.rotateMasterKey(id);
    tenants.update(id, new TenantPatch(TenantStatus.SUSPENDED, null));

    assertThat(output.getAll())
        .contains("audit event=tenant_created tenant_id=" + id)
        .contains("audit event=tenant_master_key_rotated tenant_id=" + id)
        .contains("audit event=tenant_updated tenant_id=" + id)
        .doesNotContain(created.masterKey())
        .doesNotContain(rotated);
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
