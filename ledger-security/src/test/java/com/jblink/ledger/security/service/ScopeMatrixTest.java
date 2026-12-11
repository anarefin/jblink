package com.jblink.ledger.security.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.service.domain.Role;
import com.jblink.ledger.service.model.Caller;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Port of Jblink {@code api/middleware/auth_test.go}: {@code TestGetResourceFromPath}, {@code
 * TestAuthMiddleware_ReadScopedKeysCanPOSTQueryRoutes} and the metadata cases of {@code
 * TestAuthMiddleware_Authenticate}, against the central table (07 §5), plus the scopes each role
 * grants (ADR 0005).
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
    ScopeMatrix.Decision d = scoped(key(scope), "POST", path);
    assertThat(d.granted()).isEqualTo(allowed);
    if (!allowed) {
      assertThat(d.code()).isEqualTo(ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS);
    }
  }

  @Test
  void theDenialNamesTheMissingScope() {
    ScopeMatrix.Decision d = scoped(key("ledgers:read"), "POST", "/ledgers");
    assertThat(d.message()).isEqualTo("Insufficient permissions for ledgers:write");
  }

  @Test
  void scopedKeyWithoutMetadataWriteGetsInsufficientPermissionsNotUnknownResource() {
    ScopeMatrix.Decision d = scoped(key("ledgers:read"), "POST", "/:id/metadata");
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS);
    assertThat(d.message()).isEqualTo("Insufficient permissions for metadata:write");
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({"metadata:write", "*:*", "*:write", "metadata:*"})
  void metadataWritersMayPostEntityMetadata(String scope) {
    assertThat(scoped(key(scope), "POST", "/ldg_123/metadata").granted()).isTrue();
  }

  @Test
  void anUnknownResourceIsRefusedEvenForAWildcardKey() {
    ScopeMatrix.Decision d = scoped(key("*:*"), "GET", "/unknown");
    assertThat(d.granted()).isFalse();
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_UNKNOWN_RESOURCE);
  }

  @Test
  void evenTheAdminIsRefusedAnUnknownResource() {
    ScopeMatrix.Decision d = ScopeMatrix.decide(caller(Role.ADMIN), "DELETE", "/unknown");
    assertThat(d.granted()).isFalse();
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_UNKNOWN_RESOURCE);
  }

  // ADR 0005: the scopes each role grants.
  @Test
  void aReaderMayNotPostTransactions() {
    ScopeMatrix.Decision d = ScopeMatrix.decide(caller(Role.READER), "POST", "/transactions");
    assertThat(d.granted()).isFalse();
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS);
    assertThat(d.message()).isEqualTo("Insufficient permissions for transactions:write");
    assertThat(ScopeMatrix.decide(caller(Role.READER), "GET", "/transactions/txn_1").granted())
        .isTrue();
    assertThat(ScopeMatrix.decide(caller(Role.READER), "POST", "/transactions/filter").granted())
        .isTrue();
  }

  @Test
  void aPosterMayPostTransactions() {
    assertThat(ScopeMatrix.decide(caller(Role.POSTER), "POST", "/transactions").granted()).isTrue();
    assertThat(ScopeMatrix.decide(caller(Role.POSTER), "POST", "/reconciliation/start").granted())
        .isFalse();
  }

  @ParameterizedTest(name = "ops_recon {0} {1}")
  @CsvSource({
    "POST, /reconciliation/upload",
    "GET, /reconciliation/rec_1",
    "POST, /reconciliation/matching-rules",
    "GET, /transactions/txn_1",
  })
  void opsReconMayReconcile(String method, String path) {
    assertThat(ScopeMatrix.decide(caller(Role.OPS_RECON), method, path).granted()).isTrue();
  }

  @Test
  void opsReconIsRefusedTheAdminApi() {
    ScopeMatrix.Decision d = ScopeMatrix.decide(caller(Role.OPS_RECON), "GET", "/admin/exports");
    assertThat(d.granted()).isFalse();
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS);
    assertThat(ScopeMatrix.decide(caller(Role.OPS_RECON), "POST", "/transactions").granted())
        .isFalse();
  }

  @ParameterizedTest(name = "admin {0} {1}")
  @CsvSource({
    "POST, /admin/verify-chain",
    "GET, /admin/exports",
    "POST, /admin/self-recon/run",
    "GET, /admin",
    "POST, /transactions",
    "DELETE, /balance-monitors/mon_1",
  })
  void theAdminMayDoAnything(String method, String path) {
    assertThat(ScopeMatrix.decide(caller(Role.ADMIN), method, path).granted()).isTrue();
  }

  @ParameterizedTest(name = "{0} is not admin")
  @EnumSource(
      value = Role.class,
      names = {"POSTER", "READER", "OPS_RECON"})
  void onlyTheAdminRoleReachesAdminPaths(Role role) {
    for (String path :
        List.of("/admin", "/admin/", "/admin/verify-chain", "/admin/self-recon/run")) {
      assertThat(ScopeMatrix.decide(caller(role), "POST", path).granted()).isFalse();
    }
    // A wildcard scope alone is not the admin role.
    assertThat(ScopeMatrix.decide(List.of("*:*"), false, "POST", "/admin/verify-chain").granted())
        .isFalse();
  }

  // Jledger 02-05: a removed route answers 404 GEN_NOT_FOUND to every caller, whatever its scopes.
  @ParameterizedTest(name = "{0} {1} is removed")
  @CsvSource({
    "GET, /hooks",
    "DELETE, /hooks/hook_1",
    "GET, /backup",
    "GET, /backup-s3",
    "POST, /search/ledgers",
    "POST, /multi-search",
    "GET, /accounts/acc_1",
    "GET, /mocked-account",
    "GET, /identities",
    "GET, /identities/idt_1/detokenize/first_name",
    "POST, /identities/idt_1/tokenize",
    "GET, /balances/bln_1/lineage",
    "GET, /transactions/txn_1/lineage",
    "PUT, /balances/bln_1/identity",
    // ADR 0005: API keys and tenants are gone.
    "GET, /api-keys",
    "POST, /api-keys",
    "DELETE, /api-keys/api_key_1",
    "GET, /admin/tenants",
    "POST, /admin/tenants",
    "PATCH, /admin/tenants/tnt_1",
  })
  void removedRoutesAreNotFoundForEveryCaller(String method, String path) {
    for (Caller caller : callers()) {
      ScopeMatrix.Decision d = ScopeMatrix.decide(caller, method, path);
      assertThat(d.granted()).isFalse();
      assertThat(d.code()).isEqualTo(ErrorCode.GEN_NOT_FOUND);
    }
  }

  @ParameterizedTest(name = "{0} {1} stays scoped")
  @CsvSource({
    "GET, /balances/bln_1",
    "GET, /balances/lineage",
    "GET, /transactions/txn_1/metadata",
    "GET, /balances/bln_1/at",
  })
  void liveNeighboursOfRemovedRoutesStillNeedScopes(String method, String path) {
    ScopeMatrix.Decision d = scoped(key("ledgers:read"), method, path);
    assertThat(d.granted()).isFalse();
    assertThat(d.code()).isEqualTo(ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS);
  }

  private static List<String> key(String... scopes) {
    return List.of(scopes);
  }

  /** Bare scopes, without the admin role, decided through the table directly. */
  private static ScopeMatrix.Decision scoped(List<String> scopes, String method, String path) {
    return ScopeMatrix.decide(scopes, false, method, path);
  }

  private static Caller caller(Role... roles) {
    return new Caller("spiffe://jblink.local/test", Set.of(roles));
  }

  private static List<Caller> callers() {
    return Arrays.stream(Role.values()).map(ScopeMatrixTest::caller).toList();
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
    for (Caller caller : callers()) {
      ScopeMatrix.Decision d = ScopeMatrix.decide(caller, "GET", path);
      assertThat(d.granted()).isFalse();
      assertThat(d.code()).isEqualTo(ErrorCode.AUTH_UNKNOWN_RESOURCE);
    }
  }
}
