package com.jblink.ledger.web.scope;

import static com.jblink.ledger.web.TestCallers.ADMIN;
import static com.jblink.ledger.web.TestCallers.OPS_RECON;
import static com.jblink.ledger.web.TestCallers.POSTER;
import static com.jblink.ledger.web.TestCallers.READER;
import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.security.config.SecurityConfiguration;
import com.jblink.ledger.service.domain.Role;
import com.jblink.ledger.service.domain.Scopes;
import com.jblink.ledger.web.TestCallers;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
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
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * API slice over the real security chain (ADR 0005, 07 §5, API-11): mTLS caller identity from
 * {@code X-Forwarded-Client-Cert}, every resource × action of the central scope table for every
 * role, the read-only POST exceptions, special-case segments, unknown resources, unnormalized
 * paths, {@code /admin/**} and the {@code JBLINK_GENERATED_BY} stamp.
 *
 * <p>The callers and their roles are configured in {@code src/test/resources/application.yml}.
 */
@WebMvcTest(ScopeProbeController.class)
@Import({ScopeProbeController.class, SecurityConfiguration.class})
class ScopeMatrixApiTest {

  /** Every resource reached through its own first path segment. */
  static final List<String> RESOURCES =
      List.of(
          "ledgers",
          "balances",
          "transactions",
          "balance-monitors",
          "reconciliation",
          "metadata",
          "events");

  static final Map<String, String> ACTIONS =
      Map.of(
          "GET", "read",
          "HEAD", "read",
          "POST", "write",
          "PUT", "write",
          "PATCH", "write",
          "DELETE", "delete");

  static final Map<Role, String> CALLERS =
      Map.of(
          Role.ADMIN, ADMIN, Role.POSTER, POSTER, Role.READER, READER, Role.OPS_RECON, OPS_RECON);

  @Autowired MockMvcTester mvc;
  @Autowired JsonMapper json;

  static Stream<Arguments> everyRoleResourceAndMethod() {
    List<Arguments> out = new ArrayList<>();
    for (Role role : Role.values()) {
      for (String resource : RESOURCES) {
        for (String method : ACTIONS.keySet()) {
          out.add(Arguments.of(role, resource, method));
        }
      }
    }
    return out.stream();
  }

  @ParameterizedTest(name = "{0}: {2} /{1}")
  @MethodSource("everyRoleResourceAndMethod")
  void eachRoleGetsExactlyTheScopesItGrants(Role role, String resource, String method) {
    String action = ACTIONS.get(method);
    // Two segments below the resource: never one of the read-only POST query paths.
    String path = "/" + resource + "/x_1/sub";

    MvcTestResult result = call(method, path, CALLERS.get(role));

    if (Scopes.permits(role.scopes(), resource, action)) {
      assertThat(result).hasStatusOk();
    } else {
      assertDenied(
          result,
          ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
          "Insufficient permissions for " + resource + ":" + action);
    }
  }

  @ParameterizedTest(name = "{0} {1}: {2}")
  @CsvSource({
    "GET, /ledgers, READER, 200",
    "POST, /ledgers, READER, 403",
    "POST, /transactions, POSTER, 200",
    "DELETE, /transactions/txn_1, POSTER, 403",
    "POST, /ledgers, POSTER, 403",
    "POST, /reconciliation/start, POSTER, 403",
    "POST, /reconciliation/start, OPS_RECON, 200",
    "POST, /transactions, OPS_RECON, 403",
    "DELETE, /ledgers/ldg_1, ADMIN, 200",
  })
  void rolesGrantWhatAdr0005Says(String method, String path, Role role, int status) {
    assertThat(call(method, path, CALLERS.get(role))).hasStatus(status);
  }

  @ParameterizedTest(name = "POST {0} as {1} -> {2}")
  @CsvSource({
    "/ledgers/filter, READER, 200",
    "/balances/filter, READER, 200",
    "/transactions/filter, READER, 200",
    "/transactions/filter, OPS_RECON, 200",
    "/transactions, READER, 403",
    "/refund-transaction/filter, READER, 403",
  })
  void readOnlyPostQueriesNeedOnlyRead(String path, Role role, int status) {
    assertThat(call("POST", path, CALLERS.get(role))).hasStatus(status);
  }

  @ParameterizedTest(name = "{0} {1}: {2} yes, {3} no")
  @CsvSource({
    "POST, /refund-transaction/txn_1, POSTER, READER",
    "GET, /balances-snapshots, READER, ",
    "POST, /ldg_123/metadata, POSTER, OPS_RECON",
    "POST, /:id/metadata, POSTER, READER",
  })
  void specialSegmentsMapToTheirResource(
      String method, String path, Role allowed, @Nullable Role refused) {
    assertThat(call(method, path, CALLERS.get(allowed))).hasStatusOk();
    if (refused != null) {
      assertDenied(
          call(method, path, CALLERS.get(refused)), ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS, null);
    }
  }

  // The decision must be taken on the decoded path the dispatcher routes on, not the raw URI.
  @ParameterizedTest(name = "{0} {1} as {2}")
  @CsvSource({
    "POST, /refund-transaction/f%69lter, READER",
    "POST, /transactions/%66ilter/x, READER",
    "POST, /ledgers/metad%61ta, OPS_RECON",
    "POST, /l%65dgers, POSTER",
    "DELETE, /tr%61nsactions/txn_1, POSTER",
  })
  void percentEncodedPathsAreJudgedAsTheDecodedRoute(String method, String rawPath, Role role) {
    assertDenied(
        callRaw(method, rawPath, CALLERS.get(role)), ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS, null);
  }

  @Test
  void aPercentEncodedPathGrantsWhatItsDecodedRouteGrants() {
    assertThat(callRaw("POST", "/l%65dgers", ADMIN)).hasStatusOk();
    assertThat(callRaw("POST", "/ledgers/f%69lter", READER)).hasStatusOk();
  }

  // Path parameters, empty and dot segments never reach the handler, whatever the role.
  @ParameterizedTest(name = "{0} {1} is refused")
  @CsvSource({
    "POST, /ledgers;x=1",
    "POST, /ledgers/filter;v=1",
    "POST, /ledgers/filter%3Bv=1",
    "GET, /ledgers/x;/../../hooks",
    "GET, //hooks",
    "POST, /ledgers//filter",
    "GET, /ledgers/./x",
    "GET, /ledgers/../hooks",
    "GET, /ledgers/%2E%2E/hooks",
    "GET, /ledgers/%2e/x",
    "GET, /ledgers%2F..%2Fhooks",
    "POST, /ledgers/filter%2F",
    "POST, /ledgers/f%2569lter",
    "GET, /ledgers%5C..%5Chooks",
    "GET, /ledgers/%00",
  })
  void unnormalizedPathsNeverReachTheHandler(String method, String rawPath) {
    MvcTestResult result = callRaw(method, rawPath, ADMIN);
    assertThat(result.getResponse().getStatus()).isBetween(400, 499);
    assertThat(result.getResponse().getHeader("X-Probe-Caller")).isNull();
  }

  @Test
  void anUnknownResourceIsRefused() {
    assertDenied(call("GET", "/unknown", READER), ErrorCode.AUTH_UNKNOWN_RESOURCE, null);
  }

  @Test
  void onlyTheAdminRoleReachesAdminPaths() {
    assertThat(call("POST", "/admin/self-recon/run", ADMIN)).hasStatusOk();
    for (String other : List.of(POSTER, READER, OPS_RECON)) {
      assertDenied(
          call("GET", "/admin/verify-chain", other), ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS, null);
    }
  }

  @Test
  void theCallerIsTheSpiffeIdOfItsCertificate() {
    assertThat(call("GET", "/ledgers", READER)).hasStatusOk().hasHeader("X-Probe-Caller", READER);
  }

  @Test
  void aMissingOrUntrustedCertificateIsUnauthorized() {
    assertDenied(call("GET", "/ledgers", null), ErrorCode.AUTH_MISSING_PRINCIPAL, null);
    assertDenied(
        mvc.get()
            .uri("/ledgers")
            .with(request -> {
              request.setRemoteAddr("10.9.8.7");
              request.addHeader("X-Forwarded-Client-Cert", TestCallers.xfcc(ADMIN));
              return request;
            })
            .exchange(),
        ErrorCode.AUTH_MISSING_PRINCIPAL,
        null);
  }

  @Test
  void anUnknownSpiffeIdIsForbidden() {
    assertDenied(
        call("GET", "/ledgers", "spiffe://jblink.local/stranger"),
        ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
        null);
  }

  // API-11: the JBLINK_GENERATED_BY stamp is now the caller's SPIFFE ID.
  @Test
  void postBodiesAreStampedWithTheCallerSpiffeId() throws Exception {
    String body = "{\"amount\":10.50,\"meta_data\":{\"order\":\"o-1\"},\"reference\":\"r\"}";

    MvcTestResult result = post("/transactions", POSTER, body);

    assertThat(result).hasStatusOk();
    Map<?, ?> echoed = json.readValue(result.getResponse().getContentAsString(), Map.class);
    assertThat(echoed.get("meta_data"))
        .isEqualTo(Map.of("order", "o-1", "JBLINK_GENERATED_BY", POSTER));
    assertThat(echoed.get("reference")).isEqualTo("r");
    assertThat(result.getResponse().getContentAsString()).contains("10.50");
    assertThat(result.getResponse().getHeader("X-Probe-Length"))
        .isEqualTo(String.valueOf(result.getResponse().getContentAsByteArray().length));
  }

  @Test
  void aMissingOrNonObjectMetaDataIsReplaced() throws Exception {
    for (String body : List.of("{\"name\":\"n\"}", "{\"name\":\"n\",\"meta_data\":\"x\"}")) {
      MvcTestResult result = post("/ledgers", ADMIN, body);
      Map<?, ?> echoed = json.readValue(result.getResponse().getContentAsString(), Map.class);
      assertThat(echoed.get("meta_data")).isEqualTo(Map.of("JBLINK_GENERATED_BY", ADMIN));
    }
  }

  @Test
  void nonObjectBodiesAreLeftAlone() throws Exception {
    assertThat(post("/transactions", POSTER, "not json").getResponse().getContentAsString())
        .isEqualTo("not json");
    assertThat(post("/transactions", POSTER, "[1,2]").getResponse().getContentAsString())
        .isEqualTo("[1,2]");
  }

  private MvcTestResult call(String method, String path, @Nullable String spiffeId) {
    var request = mvc.method(HttpMethod.valueOf(method)).uri(path);
    if (spiffeId != null) {
      request = request.with(TestCallers.caller(spiffeId));
    }
    return request.exchange();
  }

  /** Sends {@code rawPath} byte for byte: no template expansion or re-encoding. */
  private MvcTestResult callRaw(String method, String rawPath, String spiffeId) {
    return mvc.method(HttpMethod.valueOf(method))
        .uri(URI.create("http://localhost" + rawPath))
        .with(TestCallers.caller(spiffeId))
        .exchange();
  }

  private MvcTestResult post(String path, String spiffeId, String body) {
    return mvc.post()
        .uri(path)
        .with(TestCallers.caller(spiffeId))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private static void assertDenied(MvcTestResult result, ErrorCode code, @Nullable String message) {
    assertThat(result).hasStatus(code.status());
    assertThat(result).bodyJson().extractingPath("$.error_detail.code").isEqualTo(code.name());
    if (message != null) {
      assertThat(result).bodyJson().extractingPath("$.error").isEqualTo(message);
    }
  }
}
