package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.IdentityService;
import com.jblink.ledger.service.IdentityService.Mode;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Identity;
import com.jblink.ledger.service.model.IdentityFields;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * 07 §8, Jblink {@code TestTokenizationDisabled}: with no key provider configured, tokenizing is
 * 403 {@code IDT_TOKENIZATION_DISABLED} and nothing is changed.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class IdentityTokenizationDisabledIT {

  @Autowired IdentityService identities;
  @Autowired TenantService tenants;

  @Test
  void tokenizingWithoutAKeyIs403AndLeavesTheIdentityAlone() {
    String tenant = tenants.create(NewTenant.named("no-key", null)).tenant().tenantId();
    Identity created =
        TenantContext.callAs(
            tenant,
            () ->
                identities.create(
                    new IdentityFields(
                        null, "John", "Doe", null, null, null, null, null, null, null, null, null,
                        null, null, null, null, Map.of())));

    assertThatThrownBy(() ->
            TenantContext.callAs(
                tenant,
                () -> {
                  identities.tokenize(
                      created.identityId(), List.of("first_name"), Mode.FORMAT_PRESERVING);
                  return null;
                }))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.IDT_TOKENIZATION_DISABLED));
    assertThat(TenantContext.callAs(tenant, () -> identities.get(created.identityId())))
        .satisfies(i -> {
          assertThat(i.firstName()).isEqualTo("John");
          assertThat(i.metaData()).doesNotContainKey("tokenized_fields");
        });
  }
}
