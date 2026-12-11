package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Port of Jblink {@code api/middleware/scope.go} behaviour ({@code HasPermission}, {@code
 * ScopeCovers}, {@code CanGrantScopes}) and {@code api/apikeys_test.go TestValidateGrantedScopes}.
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

  // TestValidateGrantedScopes
  @Test
  void apiKeyCanGrantExactOwnedScopes() {
    assertThat(Scopes.canGrant(List.of("ledgers:read"), List.of("ledgers:read"))).isTrue();
  }

  @Test
  void apiKeyCanGrantScopesCoveredByWildcardAction() {
    assertThat(Scopes.canGrant(List.of("ledgers:*"), List.of("ledgers:read", "ledgers:write")))
        .isTrue();
    assertThat(Scopes.canGrant(List.of("*:*"), List.of("balance-monitors:*", "balances:delete")))
        .isTrue();
  }

  @Test
  void apiKeyCannotGrantBroaderScopes() {
    assertThat(Scopes.canGrant(List.of("ledgers:read"), List.of("ledgers:*"))).isFalse();
    assertThat(Scopes.canGrant(List.of("ledgers:*"), List.of("*:read"))).isFalse();
  }

  @Test
  void apiKeyCannotGrantOtherResourceScopes() {
    assertThat(Scopes.canGrant(List.of("ledgers:read"), List.of("transactions:write"))).isFalse();
  }

  @Test
  void apiKeyCannotGrantInvalidScopes() {
    assertThat(Scopes.canGrant(List.of("*:*"), List.of("invalid"))).isFalse();
  }

  @Test
  void validScopesNameAKnownResourceAndAction() {
    assertThat(Scopes.isValid("balance-monitors:delete")).isTrue();
    assertThat(Scopes.isValid("*:*")).isTrue();
    assertThat(Scopes.isValid("ledgers:admin")).isFalse();
    assertThat(Scopes.isValid("widgets:read")).isFalse();
    assertThat(Scopes.isValid("read")).isFalse();
  }
}
