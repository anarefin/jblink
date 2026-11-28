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
    "/accounts/123, accounts",
    "/mocked-account, accounts",
    "/transactions, transactions",
    "/refund-transaction/txn_1, transactions",
    "/identities/xyz, identities",
    "/balances, balances",
    "/balances-snapshots, balances",
    "/balance-monitors, balance-monitors",
    "/hooks, hooks",
    "/api-keys, api-keys",
    "/search, search",
    "/multi-search, search",
    "/reconciliation, reconciliation",
    "/metadata, metadata",
    "/:id/metadata, metadata",
    "/ldg_123/metadata, metadata",
    "/backup, backup",
  })
  void mapsThePathToItsResource(String path, String resource) {
    assertThat(ScopeMatrix.resourceFor(path)).contains(resource);
  }

  @ParameterizedTest(name = "{0} is unknown")
  @CsvSource({"/unknown", "''", "/", "/ledgersx"})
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
    "/accounts/filter, accounts:read, true",
    "/identities/filter, identities:read, true",
    "/transactions/filter, transactions:read, true",
    "/search/transactions, search:read, true",
    "/multi-search, search:read, true",
    "/ledgers/filter, ledgers:write, true",
    "/transactions/filter, transactions:write, true",
    "/search/transactions, search:write, true",
    "/transactions, transactions:read, false",
    "/refund-transaction/filter, transactions:read, false",
    "/search/reindex, search:read, false",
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
    ScopeMatrix.Decision d = ScopeMatrix.decide(key("search:read"), "POST", "/search/reindex");
    assertThat(d.message()).isEqualTo("Insufficient permissions for search:write");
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
    assertThat(ScopeMatrix.decide(new Caller.MasterKey(), "POST", "/hooks").granted()).isTrue();
  }

  @Test
  void hooksNeedTheMasterKeyOrAHooksWildcardScope() {
    ScopeMatrix.Decision d =
        ScopeMatrix.decide(key("hooks:read", "hooks:write", "hooks:delete"), "GET", "/hooks");
    assertThat(d.granted()).isFalse();
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_MASTER_KEY_REQUIRED);

    assertThat(ScopeMatrix.decide(key("hooks:*"), "POST", "/hooks/hk_1").granted()).isTrue();
    assertThat(ScopeMatrix.decide(key("*:*"), "DELETE", "/hooks/hk_1").granted()).isTrue();
  }

  private static Caller key(String... scopes) {
    return new Caller.ApiKey("api_key_test", "owner_test", List.of(scopes), java.time.Instant.MAX);
  }

  // Fail closed: a path that is not in canonical decoded form is never granted, to any caller.
  // Ticket 29 (07 §8): detokenizing returns plaintext PII, so both routes need identities:write
  // (or the master key); a read-only key gets 403 on either.
  @ParameterizedTest(name = "{0} {1} needs identities:write")
  @CsvSource({
    "GET, /identities/idt_1/detokenize/first_name",
    "POST, /identities/idt_1/detokenize",
  })
  void detokenizingNeedsWriteScope(String method, String path) {
    ScopeMatrix.Decision readOnly = ScopeMatrix.decide(key("identities:read"), method, path);
    assertThat(readOnly.granted()).isFalse();
    assertThat(readOnly.code()).isEqualTo(ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS);
    assertThat(ScopeMatrix.decide(key("identities:write"), method, path).granted()).isTrue();
    assertThat(ScopeMatrix.decide(new Caller.MasterKey(), method, path).granted()).isTrue();
    assertThat(ScopeMatrix.actionFor(method, path)).contains("write");
  }

  @Test
  void otherIdentityReadsStayReads() {
    assertThat(
            ScopeMatrix.decide(key("identities:read"), "GET", "/identities/idt_1/tokenized-fields")
                .granted())
        .isTrue();
    assertThat(ScopeMatrix.decide(key("identities:read"), "GET", "/identities/idt_1").granted())
        .isTrue();
  }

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
