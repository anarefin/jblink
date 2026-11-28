package com.jblink.ledger.web.scope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.security.config.SecurityConfiguration;
import com.jblink.ledger.service.ApiKeyService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.VerifiedApiKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * API slice over the real security chain (07 §4.3, §5, API-11): every resource × action of the
 * central scope table, the read-only POST exceptions, special-case segments, unknown resources,
 * hooks, wildcards and the {@code BLNK_GENERATED_BY} stamp. Ports the HTTP scenarios of Blnk {@code
 * api/middleware/auth_test.go TestAuthMiddleware_Authenticate}.
 *
 * <p>A test key's plaintext is {@code key:<scope>,<scope>...[@<api_key_id>]}; the mocked {@link
 * ApiKeyService} verifies it into a key of tenant {@value #TENANT} with those scopes.
 */
@WebMvcTest(ScopeProbeController.class)
@Import(SecurityConfiguration.class)
class ScopeMatrixApiTest {

  static final String TENANT = "tnt_scope";
  static final String MASTER = "mk_tnt_scope_secret";
  static final String KEY_ID = "api_key_probe";

  /** Every resource reached through its own first path segment (hooks are covered separately). */
  static final List<String> RESOURCES =
      List.of(
          "ledgers",
          "balances",
          "accounts",
          "identities",
          "transactions",
          "balance-monitors",
          "api-keys",
          "search",
          "reconciliation",
          "metadata",
          "backup");

  static final Map<String, String> ACTIONS =
      Map.of(
          "GET", "read",
          "HEAD", "read",
          "POST", "write",
          "PUT", "write",
          "PATCH", "write",
          "DELETE", "delete");

  @MockitoBean TenantService tenantService;
  @MockitoBean ApiKeyService apiKeys;

  @Autowired MockMvcTester mvc;
  @Autowired JsonMapper json;

  @BeforeEach
  void credentials() {
    given(tenantService.authenticateMasterKey(MASTER)).willReturn(TENANT);
    given(tenantService.get(TENANT))
        .willReturn(
            new com.jblink.ledger.service.model.Tenant(
                TENANT,
                "scope",
                com.jblink.ledger.service.model.TenantStatus.ACTIVE,
                null,
                false,
                Map.of(),
                Map.of(),
                Instant.now()));
    given(apiKeys.verify(anyString()))
        .willAnswer(inv -> {
          String key = inv.getArgument(0);
          if (key.equals("key:expired")) {
            throw new UnauthorizedException(ErrorCode.AUTH_EXPIRED_API_KEY, "API key is expired");
          }
          if (!key.startsWith("key:")) {
            throw new UnauthorizedException(ErrorCode.AUTH_INVALID_API_KEY, "invalid API key");
          }
          int at = key.indexOf('@');
          List<String> scopes = List.of(key.substring(4, at < 0 ? key.length() : at).split(","));
          return new VerifiedApiKey(
              at < 0 ? KEY_ID : key.substring(at + 1),
              TENANT,
              "owner_probe",
              scopes,
              Instant.now().plus(1, ChronoUnit.DAYS),
              key.length() > 16 ? key.substring(0, 16) : key);
        });
  }

  static Stream<Arguments> everyResourceAndMethod() {
    List<Arguments> out = new ArrayList<>();
    for (String resource : RESOURCES) {
      for (String method : ACTIONS.keySet()) {
        out.add(Arguments.of(resource, method));
      }
    }
    return out.stream();
  }

  @ParameterizedTest(name = "{1} /{0}")
  @MethodSource("everyResourceAndMethod")
  void eachResourceAndActionNeedsItsOwnScope(String resource, String method) {
    String action = ACTIONS.get(method);
    // Two segments below the resource: never one of the read-only POST query paths.
    String path = "/" + resource + "/x_1/sub";

    assertThat(call(method, path, "key:" + resource + ":" + action)).hasStatusOk();
    assertThat(call(method, path, "key:" + resource + ":*")).hasStatusOk();
    assertThat(call(method, path, "key:*:" + action)).hasStatusOk();

    String other = action.equals("read") ? "write" : "read";
    assertDenied(
        call(method, path, "key:" + resource + ":" + other + ",ledgerx:" + action),
        ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
        "Insufficient permissions for " + resource + ":" + action);
  }

  @ParameterizedTest(name = "POST {0} with {1} -> {2}")
  @CsvSource({
    "/ledgers/filter, ledgers:read, 200",
    "/balances/filter, balances:read, 200",
    "/accounts/filter, accounts:read, 200",
    "/identities/filter, identities:read, 200",
    "/transactions/filter, transactions:read, 200",
    "/search/transactions, search:read, 200",
    "/multi-search, search:read, 200",
    "/transactions/filter, transactions:write, 200",
    "/transactions, transactions:read, 403",
    "/refund-transaction/filter, transactions:read, 403",
    "/search/reindex, search:read, 403",
  })
  void readOnlyPostQueriesNeedOnlyRead(String path, String scope, int status) {
    assertThat(call("POST", path, "key:" + scope)).hasStatus(status);
  }

  @ParameterizedTest(name = "{0} {1} needs {2}")
  @CsvSource({
    "POST, /refund-transaction/txn_1, transactions:write, transactions:read",
    "GET, /mocked-account, accounts:read, ledgers:read",
    "GET, /balances-snapshots, balances:read, accounts:read",
    "POST, /multi-search, search:read, ledgers:read",
    "POST, /ldg_123/metadata, metadata:write, ledgers:write",
    "POST, /:id/metadata, metadata:write, ledgers:read",
  })
  void specialSegmentsMapToTheirResource(
      String method, String path, String needed, String insufficient) {
    assertThat(call(method, path, "key:" + needed)).hasStatusOk();
    assertDenied(
        call(method, path, "key:" + insufficient), ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS, null);
  }

  @Test
  void anUnknownResourceIsRefused() {
    assertDenied(
        call("GET", "/unknown", "key:*:*"),
        ErrorCode.AUTH_UNKNOWN_RESOURCE,
        "Unknown resource type");
  }

  @Test
  void hooksNeedTheMasterKeyOrAHooksWildcardScope() {
    assertDenied(
        call("GET", "/hooks", "key:hooks:read,hooks:write,hooks:delete"),
        ErrorCode.AUTH_MASTER_KEY_REQUIRED,
        null);
    assertThat(call("POST", "/hooks", "key:hooks:*")).hasStatusOk();
    assertThat(call("DELETE", "/hooks/hk_1", "key:*:*")).hasStatusOk();
    assertThat(call("PUT", "/hooks/hk_1", MASTER)).hasStatusOk();
  }

  @Test
  void theMasterKeyMayCallAnything() {
    assertThat(call("DELETE", "/unknown", MASTER)).hasStatusOk();
    assertThat(call("POST", "/transactions", MASTER)).hasStatusOk();
  }

  @Test
  void aVerifiedKeyBindsItsTenant() {
    assertThat(call("GET", "/ledgers", "key:ledgers:read"))
        .hasStatusOk()
        .hasHeader("X-Probe-Tenant", TENANT);
  }

  @Test
  void invalidAndExpiredKeysAreUnauthorized() {
    assertDenied(call("GET", "/ledgers", "garbage"), ErrorCode.AUTH_INVALID_API_KEY, null);
    assertDenied(call("GET", "/ledgers", "key:expired"), ErrorCode.AUTH_EXPIRED_API_KEY, null);
    assertDenied(call("GET", "/ledgers", null), ErrorCode.AUTH_MISSING_API_KEY, null);
  }

  @Test
  void lastUsedIsRecordedAtMostOncePerMinute() {
    String key = "key:ledgers:read@api_key_last_used";
    assertThat(call("GET", "/ledgers", key)).hasStatusOk();
    assertThat(call("GET", "/ledgers", key)).hasStatusOk();
    verify(apiKeys, timeout(2000).times(1)).recordUse("api_key_last_used");
  }

  // API-11, TestInjectAPIKeyToMetadata
  @Test
  void postBodiesFromAnApiKeyAreStampedWithTheKeyId() throws Exception {
    String body = "{\"amount\":10.50,\"meta_data\":{\"order\":\"o-1\"},\"reference\":\"r\"}";

    MvcTestResult result = post("/transactions", "key:transactions:write", body);

    assertThat(result).hasStatusOk();
    Map<?, ?> echoed = json.readValue(result.getResponse().getContentAsString(), Map.class);
    assertThat(echoed.get("meta_data"))
        .isEqualTo(Map.of("order", "o-1", "BLNK_GENERATED_BY", KEY_ID));
    assertThat(echoed.get("reference")).isEqualTo("r");
    assertThat(result.getResponse().getContentAsString()).contains("10.50");
    assertThat(result.getResponse().getHeader("X-Probe-Length"))
        .isEqualTo(String.valueOf(result.getResponse().getContentAsByteArray().length));
  }

  @Test
  void aMissingOrNonObjectMetaDataIsReplaced() throws Exception {
    for (String body : List.of("{\"name\":\"n\"}", "{\"name\":\"n\",\"meta_data\":\"x\"}")) {
      MvcTestResult result = post("/ledgers", "key:ledgers:write", body);
      Map<?, ?> echoed = json.readValue(result.getResponse().getContentAsString(), Map.class);
      assertThat(echoed.get("meta_data")).isEqualTo(Map.of("BLNK_GENERATED_BY", KEY_ID));
    }
  }

  @Test
  void masterKeyBodiesAndNonJsonBodiesAreLeftAlone() throws Exception {
    String body = "{\"meta_data\":{\"order\":\"o-1\"}}";
    assertThat(post("/transactions", MASTER, body).getResponse().getContentAsString())
        .isEqualTo(body);
    assertThat(
            post("/transactions", "key:transactions:write", "not json")
                .getResponse()
                .getContentAsString())
        .isEqualTo("not json");
    assertThat(
            post("/transactions", "key:transactions:write", "[1,2]")
                .getResponse()
                .getContentAsString())
        .isEqualTo("[1,2]");
  }

  private MvcTestResult call(
      String method, String path, @org.jspecify.annotations.Nullable String key) {
    var request = mvc.method(HttpMethod.valueOf(method)).uri(path);
    if (key != null) {
      request = request.header("X-Blnk-Key", key);
    }
    return request.exchange();
  }

  private MvcTestResult post(String path, String key, String body) {
    return mvc.post()
        .uri(path)
        .header("X-Blnk-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private static void assertDenied(
      MvcTestResult result, ErrorCode code, @org.jspecify.annotations.Nullable String message) {
    assertThat(result).hasStatus(code.status());
    assertThat(result).bodyJson().extractingPath("$.error_detail.code").isEqualTo(code.name());
    if (message != null) {
      assertThat(result).bodyJson().extractingPath("$.error").isEqualTo(message);
    }
  }
}
