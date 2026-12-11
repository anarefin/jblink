package com.jblink.ledger.security.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.security.config.ErrorEnvelopeWriter;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.service.model.TenantStatus;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Jledger 19 (D-119.1): in gateway mode the ledger verifies no credential. It trusts the tenant,
 * subject, roles and scopes the gateway in front of it sends, mapped exactly like a JWT's claims.
 */
class GatewayAuthenticationFilterTest {

  static final String TENANT = "tnt_01a26464-732b-7e18-881f-c302fdf4ba62";
  static final String PLATFORM_KEY = "platform-key-for-tests";

  final TenantService tenants = mock(TenantService.class);
  final ErrorEnvelopeWriter errors = new ErrorEnvelopeWriter(JsonMapper.builder().build());

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void aTenantAdminCallerIsTheTenantsMasterKeyEquivalent() throws Exception {
    active(TENANT);
    MockHttpServletRequest request = request("/transactions");
    request.addHeader("X-Jblink-Tenant", TENANT);
    request.addHeader("X-Jblink-Subject", "user-42");
    request.addHeader("X-Jblink-Roles", "tenant_admin");

    LedgerAuthentication caller = passed(filter(null), request);

    assertThat(caller.tenantId()).contains(TENANT);
    assertThat(caller.getName()).isEqualTo("user-42");
    assertThat(caller.caller()).containsInstanceOf(Caller.MasterKey.class);
    assertThat(authorities(caller)).contains(LedgerAuthentication.ALL_SCOPES);
  }

  @Test
  void otherCallersHoldOnlyTheScopesTheGatewayGrants() throws Exception {
    active(TENANT);
    MockHttpServletRequest request = request("/transactions");
    request.addHeader("X-Jblink-Tenant", TENANT);
    request.addHeader("X-Jblink-Subject", "payments-svc");
    request.addHeader("X-Jblink-Scopes", "transactions:write balances:read not-a-scope");

    LedgerAuthentication caller = passed(filter(null), request);

    assertThat(caller.caller()).containsInstanceOf(Caller.ApiKey.class);
    assertThat(authorities(caller))
        .contains("transactions:write", "balances:read")
        .doesNotContain("not-a-scope", LedgerAuthentication.ALL_SCOPES);
  }

  @Test
  void withoutASubjectTheCallerIsLabelledGateway() throws Exception {
    active(TENANT);
    MockHttpServletRequest request = request("/balances");
    request.addHeader("X-Jblink-Tenant", TENANT);
    request.addHeader("X-Jblink-Roles", "tenant_admin");

    assertThat(passed(filter(null), request).getName()).isEqualTo("gateway");
  }

  @Test
  void aPlatformAdminNeedsNoTenant() throws Exception {
    MockHttpServletRequest request = request("/admin/tenants");
    request.addHeader("X-Jblink-Subject", "ops");
    request.addHeader("X-Jblink-Roles", "platform_admin");

    LedgerAuthentication caller = passed(filter(null), request);

    assertThat(caller.tenantId()).isEmpty();
    assertThat(authorities(caller)).contains(LedgerAuthentication.ROLE_PLATFORM_ADMIN);
  }

  @Test
  void thePlatformKeyStillAuthenticatesThePlatformAdmin() throws Exception {
    MockHttpServletRequest request = request("/admin/tenants");
    request.addHeader("X-Platform-Key", PLATFORM_KEY);

    LedgerAuthentication caller = passed(filter(null), request);

    assertThat(caller.getName()).isEqualTo("platform_admin");
    assertThat(authorities(caller)).contains(LedgerAuthentication.ROLE_PLATFORM_ADMIN);

    MockHttpServletRequest wrong = request("/admin/tenants");
    wrong.addHeader("X-Platform-Key", "not-the-key");
    assertThat(refused(filter(null), wrong).getStatus()).isEqualTo(401);
    assertThat(wrong.getAttribute(GatewayAuthenticationFilter.SECRET_REFUSED_ATTRIBUTE)).isNull();
  }

  @Test
  void noGatewayHeadersLeaveTheRequestUnauthenticated() throws Exception {
    MockHttpServletRequest request = request("/transactions");
    // A credential header is not checked (nor honoured) in gateway mode.
    request.addHeader("X-Jblink-Key", "mk_" + TENANT + "_whatever-secret-value");
    AtomicReference<@Nullable Authentication> seen = new AtomicReference<>();
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter(null)
        .doFilter(
            request,
            response,
            (req, res) -> seen.set(SecurityContextHolder.getContext().getAuthentication()));

    assertThat(seen.get()).isNull();
    assertThat(response.getStatus()).isEqualTo(200);
  }

  @Test
  void anUnknownTenantIsRefused() throws Exception {
    when(tenants.get(TENANT)).thenThrow(new NotFoundException(ErrorCode.TENANT_NOT_FOUND, "nf"));
    MockHttpServletRequest request = request("/transactions");
    request.addHeader("X-Jblink-Tenant", TENANT);

    MockHttpServletResponse response = refused(filter(null), request);

    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getContentAsString()).contains("AUTH_MISSING_PRINCIPAL");
  }

  @Test
  void aSuspendedTenantIsRefused() throws Exception {
    when(tenants.get(TENANT)).thenReturn(tenant(TENANT, TenantStatus.SUSPENDED));
    MockHttpServletRequest request = request("/transactions");
    request.addHeader("X-Jblink-Tenant", TENANT);

    MockHttpServletResponse response = refused(filter(null), request);

    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(response.getContentAsString()).contains("TENANT_SUSPENDED");
  }

  @Test
  void withASharedSecretConfiguredTheGatewayMustPresentIt() throws Exception {
    active(TENANT);
    GatewayAuthenticationFilter filter = filter("gateway-shared-secret-1234");

    MockHttpServletRequest missing = request("/transactions");
    missing.addHeader("X-Jblink-Tenant", TENANT);
    assertThat(refused(filter, missing).getStatus()).isEqualTo(401);
    // Flagged for the brute-force guard: only these refusals are charged in gateway mode.
    assertThat(missing.getAttribute(GatewayAuthenticationFilter.SECRET_REFUSED_ATTRIBUTE))
        .isEqualTo(Boolean.TRUE);

    MockHttpServletRequest wrong = request("/transactions");
    wrong.addHeader("X-Jblink-Tenant", TENANT);
    wrong.addHeader("X-Jblink-Gateway-Secret", "nope");
    assertThat(refused(filter, wrong).getStatus()).isEqualTo(401);

    MockHttpServletRequest right = request("/transactions");
    right.addHeader("X-Jblink-Tenant", TENANT);
    right.addHeader("X-Jblink-Roles", "tenant_admin");
    right.addHeader("X-Jblink-Gateway-Secret", "gateway-shared-secret-1234");
    assertThat(passed(filter, right).tenantId()).contains(TENANT);
  }

  @Test
  void publicPathsAreNotFiltered() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/health");
    request.addHeader("X-Jblink-Gateway-Secret", "nope");
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter("gateway-shared-secret-1234").doFilter(request, response, (req, res) -> {});

    assertThat(response.getStatus()).isEqualTo(200);
  }

  private GatewayAuthenticationFilter filter(@Nullable String sharedSecret) {
    return new GatewayAuthenticationFilter(tenants, errors, sharedSecret, PLATFORM_KEY);
  }

  private void active(String tenantId) {
    when(tenants.get(tenantId)).thenReturn(tenant(tenantId, TenantStatus.ACTIVE));
  }

  private static Tenant tenant(String id, TenantStatus status) {
    return new Tenant(id, "t", status, Map.of(), Instant.EPOCH, "UTC");
  }

  private static MockHttpServletRequest request(String path) {
    return new MockHttpServletRequest("POST", path);
  }

  private static LedgerAuthentication passed(
      GatewayAuthenticationFilter filter, MockHttpServletRequest request) throws Exception {
    AtomicReference<@Nullable Authentication> seen = new AtomicReference<>();
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(
        request,
        response,
        (req, res) -> seen.set(SecurityContextHolder.getContext().getAuthentication()));
    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(seen.get()).isInstanceOf(LedgerAuthentication.class);
    return (LedgerAuthentication) seen.get();
  }

  private static MockHttpServletResponse refused(
      GatewayAuthenticationFilter filter, MockHttpServletRequest request) throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    boolean[] reached = {false};
    filter.doFilter(request, response, (req, res) -> reached[0] = true);
    assertThat(reached[0]).isFalse();
    return response;
  }

  private static java.util.List<String> authorities(LedgerAuthentication caller) {
    return caller.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
  }
}
