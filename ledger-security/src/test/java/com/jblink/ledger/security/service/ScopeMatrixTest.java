package com.jblink.ledger.security.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.service.model.Caller;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Port of Jblink {@code api/middleware/auth_test.go}: {@code TestGetResourceFromPath}, {@code
 * TestAuthMiddleware_ReadScopedKeysCanPOSTQueryRoutes} and the metadata cases of {@code
 * TestAuthMiddleware_Authenticate}, against the central table (07 §5).
 */
class ScopeMatrixTest {

  // TestGetResourceFromPath
  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
    "/ledgers, ledgers",
    "/transactions, transactions",
    "/refund-transaction/txn_1, transactions",
    "/balances, balances",
    "/balances-snapshots, balances",
    "/balance-monitors, balance-monitors",
    "/api-keys, api-keys",
    "/reconciliation, reconciliation",
    "/metadata, metadata",
    "/:id/metadata, metadata",
    "/ldg_123/metadata, metadata",
    "/events, events",
  })
  void mapsThePathToItsResource(String path, String resource) {
    assertThat(ScopeMatrix.resourceFor(path)).contains(resource);
  }

  @ParameterizedTest(name = "{0} is unknown")
  @CsvSource({
    "/unknown",
    "''",
    "/",
    "/ledgersx",
    // jledger ticket 04: search and accounts are removed.
    "/accounts/123",
    "/mocked-account",
    "/search/ledgers",
    "/multi-search"
  })
  void unknownSegmentsMapToNoResource(String path) {
    assertThat(ScopeMatrix.resourceFor(path)).isEmpty();
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
    "GET, read",
    "HEAD, read",
    "POST, write",
    "PUT, write",
    "PATCH, write",
    "DELETE, delete"
  })
  void mapsTheMethodToItsAction(String method, String action) {
    assertThat(ScopeMatrix.actionFor(method, "/ledgers")).contains(action);
  }

  @Test
  void otherMethodsMapToNoAction() {
    assertThat(ScopeMatrix.actionFor("OPTIONS", "/ledgers")).isEmpty();
  }

  // TestAuthMiddleware_ReadScopedKeysCanPOSTQueryRoutes
  @ParameterizedTest(name = "{0} with {1} -> {2}")
  @CsvSource({
    "/ledgers/filter, ledgers:read, true",
    "/balances/filter, balances:read, true",
    "/transactions/filter, transactions:read, true",
    "/ledgers/filter, ledgers:write, true",
    "/transactions/filter, transactions:write, true",
    "/transactions, transactions:read, false",
    "/refund-transaction/filter, transactions:read, false",
  })
  void readScopedKeysCanPostQueryRoutes(String path, String scope, boolean allowed) {
    ScopeMatrix.Decision d = ScopeMatrix.decide(key(scope), "POST", path);
    assertThat(d.granted()).isEqualTo(allowed);
    if (!allowed) {
      assertThat(d.code()).isEqualTo(ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS);
    }
  }

  @Test
  void theDenialNamesTheMissingScope() {
    ScopeMatrix.Decision d = ScopeMatrix.decide(key("ledgers:read"), "POST", "/ledgers");
    assertThat(d.message()).isEqualTo("Insufficient permissions for ledgers:write");
  }

  @Test
  void scopedKeyWithoutMetadataWriteGetsInsufficientPermissionsNotUnknownResource() {
    ScopeMatrix.Decision d = ScopeMatrix.decide(key("ledgers:read"), "POST", "/:id/metadata");
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS);
    assertThat(d.message()).isEqualTo("Insufficient permissions for metadata:write");
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({"metadata:write", "*:*", "*:write", "metadata:*"})
  void metadataWritersMayPostEntityMetadata(String scope) {
    assertThat(ScopeMatrix.decide(key(scope), "POST", "/ldg_123/metadata").granted()).isTrue();
  }

  @Test
  void anUnknownResourceIsRefusedEvenForAWildcardKey() {
    ScopeMatrix.Decision d = ScopeMatrix.decide(key("*:*"), "GET", "/unknown");
    assertThat(d.granted()).isFalse();
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_UNKNOWN_RESOURCE);
  }

  @Test
  void theMasterKeyIsGrantedEverything() {
    assertThat(ScopeMatrix.decide(new Caller.MasterKey(), "DELETE", "/unknown").granted()).isTrue();
  }

  @Test
  void hooksAreAnUnknownResource() {
    ScopeMatrix.Decision d = ScopeMatrix.decide(key("*:*"), "GET", "/hooks");
    assertThat(d.granted()).isFalse();
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_UNKNOWN_RESOURCE);
  }

  // D-105.1: identities (and with them the detokenize write rule) are removed.
  @ParameterizedTest(name = "{0} {1} is an unknown resource")
  @CsvSource({
    "GET, /identities",
    "GET, /identities/idt_1/detokenize/first_name",
    "POST, /identities/idt_1/detokenize",
  })
  void identitiesAreAnUnknownResource(String method, String path) {
    ScopeMatrix.Decision d = ScopeMatrix.decide(key("*:*"), method, path);
    assertThat(d.granted()).isFalse();
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_UNKNOWN_RESOURCE);
  }

  private static Caller key(String... scopes) {
    return new Caller.ApiKey("api_key_test", "owner_test", List.of(scopes), java.time.Instant.MAX);
  }

  // Fail closed: a path that is not in canonical decoded form is never granted, to any caller.
  @ParameterizedTest(name = "{0} is refused")
  @CsvSource({
    "/ledgers/../hooks",
    "/ledgers/./x",
    "//ledgers",
    "/ledgers//x",
    "/ledgers;x=1",
    "/ledgers/x;v=1",
    "/ledgers%2Fx",
    "/ledgers\\x",
    "ledgers",
    "''",
  })
  void nonCanonicalPathsAreRefused(String path) {
    ScopeMatrix.Decision d = ScopeMatrix.decide(key("*:*"), "GET", path);
    assertThat(d.granted()).isFalse();
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_UNKNOWN_RESOURCE);
    assertThat(ScopeMatrix.decide(new Caller.MasterKey(), "GET", path).granted()).isFalse();
  }
}
