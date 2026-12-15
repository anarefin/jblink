package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Port of Jblink {@code api/middleware/scope.go} behaviour ({@code HasPermission}, {@code
 * ScopeCovers}).
 */
class ScopesTest {

  @Test
  void anExactScopePermitsOnlyItsResourceAndAction() {
    assertThat(Scopes.permits(List.of("ledgers:read"), "ledgers", "read")).isTrue();
    assertThat(Scopes.permits(List.of("ledgers:read"), "ledgers", "write")).isFalse();
    assertThat(Scopes.permits(List.of("ledgers:read"), "balances", "read")).isFalse();
  }

  @Test
  void wildcardsWorkForResourceAndAction() {
    assertThat(Scopes.permits(List.of("*:*"), "balance-monitors", "delete")).isTrue();
    assertThat(Scopes.permits(List.of("*:write"), "metadata", "write")).isTrue();
    assertThat(Scopes.permits(List.of("*:write"), "metadata", "read")).isFalse();
    assertThat(Scopes.permits(List.of("metadata:*"), "metadata", "write")).isTrue();
    assertThat(Scopes.permits(List.of("metadata:*"), "ledgers", "write")).isFalse();
  }

  @Test
  void malformedScopesPermitNothing() {
    assertThat(Scopes.permits(List.of("read", "ledgers:read:x", ""), "ledgers", "read")).isFalse();
  }

  @Test
  void validScopesNameAKnownResourceAndAction() {
    assertThat(Scopes.isValid("balance-monitors:delete")).isTrue();
    assertThat(Scopes.isValid("*:*")).isTrue();
    assertThat(Scopes.isValid("ledgers:admin")).isFalse();
    assertThat(Scopes.isValid("widgets:read")).isFalse();
    assertThat(Scopes.isValid("read")).isFalse();
    assertThat(Scopes.isValid("api-keys:read")).isFalse();
  }

  @Test
  void everyRoleGrantsOnlyValidScopes() {
    for (Role role : Role.values()) {
      assertThat(role.scopes()).allMatch(Scopes::isValid);
    }
    assertThat(Role.fromWireName(" OPS_RECON ")).contains(Role.OPS_RECON);
    assertThat(Role.fromWireName("owner")).isEmpty();
  }
}
