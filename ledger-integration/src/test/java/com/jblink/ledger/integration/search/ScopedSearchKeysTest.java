package com.jblink.ledger.integration.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/** 07 §3: Typesense {@code generateScopedSearchKey}, checked against Typesense's documented key. */
class ScopedSearchKeysTest {

  @Test
  void matchesTypesensesDocumentedExample() {
    String scoped =
        ScopedSearchKeys.generate(
            "RN23GFr1s6jQ9kgSNg2O7fYcAUXU7127",
            "{\"filter_by\":\"company_id:124\",\"expires_at\":1906054106}");
    assertThat(scoped)
        .isEqualTo(
            "OW9DYWZGS1Q1RGdSbmo0S1QrOWxhbk9PL2kxbTU1eXA3bCthdmE5eXJKRT1STjIzeyJmaWx0ZXJfYnkiOiJjb21wYW55X2lkOjEyNCIsImV4cGlyZXNfYXQiOjE5MDYwNTQxMDZ9");
  }

  @Test
  void theTenantKeyEmbedsTheTenantFilter() {
    String scoped = ScopedSearchKeys.forTenant("parentkey-0123456789", "tnt_b");
    String decoded = new String(Base64.getDecoder().decode(scoped), StandardCharsets.UTF_8);
    assertThat(decoded)
        .endsWith("pare{\"filter_by\":\"tenant_id:=`tnt_b`\",\"filter_curated_hits\":true}");
  }

  @Test
  void theSearchKeyIsDerivedFromTheAdminKeyAndStable() {
    assertThat(ScopedSearchKeys.searchKeyValue("admin-a"))
        .isEqualTo(ScopedSearchKeys.searchKeyValue("admin-a"))
        .isNotEqualTo(ScopedSearchKeys.searchKeyValue("admin-b"))
        .doesNotContain("admin-a")
        .hasSize(64);
  }
}
