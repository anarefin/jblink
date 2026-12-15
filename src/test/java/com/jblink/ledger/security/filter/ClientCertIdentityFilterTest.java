package com.jblink.ledger.security.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.actor.ActorContext;
import com.jblink.ledger.security.config.ErrorEnvelopeWriter;
import com.jblink.ledger.security.config.LedgerSecurityProperties;
import com.jblink.ledger.security.config.LedgerSecurityProperties.CallerEntry;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.service.domain.Role;
import com.jblink.ledger.service.model.Caller;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

/** ADR 0005: the caller is the SPIFFE ID of the client certificate the mTLS proxy forwards. */
class ClientCertIdentityFilterTest {

  static final String GATEWAY = "spiffe://jblink.local/gateway";
  static final String OPS = "spiffe://jblink.local/ops";
  static final String PROXY = "172.30.0.5";

  static final LedgerSecurityProperties PROPERTIES =
      new LedgerSecurityProperties(
          true,
          List.of("172.30.0.0/24", "::1/128"),
          List.of(
              new CallerEntry(GATEWAY, List.of("poster", "reader")),
              new CallerEntry(OPS, List.of("ops_recon"))));

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void aMissingHeaderIs401() throws Exception {
    Outcome out = run(request(PROXY, null), true);

    assertRefused(out, 401, "AUTH_MISSING_PRINCIPAL");
  }

  @Test
  void aValidHeaderFromAnUntrustedAddressIs401() throws Exception {
    Outcome out = run(request("10.9.9.9", "By=spiffe://jblink.local/ledger;URI=" + GATEWAY), true);

    assertRefused(out, 401, "AUTH_MISSING_PRINCIPAL");
  }

  @ParameterizedTest(name = "malformed: {0}")
  @ValueSource(
      strings = {
        "URI=\"spiffe://jblink.local/gateway",
        "URI",
        "=spiffe://jblink.local/gateway",
        "By=a;;URI=spiffe://jblink.local/gateway",
        "URI=spiffe://jblink.local/gateway,",
        "URI=\"spiffe://jblink.local/gateway\"x",
        "URI=spiffe://jblink.local/gate\"way",
        "URI=spiffe://jblink.local/gateway;URI=spiffe://jblink.local/ops",
        "Hash=abc;Subject=\"CN=x\"",
        "URI=",
        " ",
      })
  void aMalformedHeaderIs401(String header) throws Exception {
    Outcome out = run(request(PROXY, header), true);

    assertRefused(out, 401, "AUTH_MISSING_PRINCIPAL");
  }

  @ParameterizedTest(name = "not spiffe: {0}")
  @ValueSource(
      strings = {
        "URI=https://jblink.local/gateway",
        "URI=jblink.local/gateway",
        "URI=SPIFFE://jblink.local/gateway",
        "URI=spiffe://jblink.local:443/gateway",
        "URI=\"spiffe://jblink.local/gateway?x=1\"",
      })
  void aUriThatIsNotASpiffeIdIs401(String header) throws Exception {
    Outcome out = run(request(PROXY, header), true);

    assertRefused(out, 401, "AUTH_MISSING_PRINCIPAL");
  }

  @Test
  void aMultiHopHeaderUsesTheLastElement() throws Exception {
    // The first hop claims the admin's identity; only our sidecar's (the last) element counts.
    String header =
        "By=spiffe://jblink.local/edge;URI="
            + OPS
            + ",By=spiffe://jblink.local/ledger;URI="
            + GATEWAY;

    Outcome out = run(request(PROXY, header), true);

    assertThat(out.caller()).isEqualTo(new Caller(GATEWAY, Set.of(Role.POSTER, Role.READER)));
  }

  @Test
  void repeatedHeaderFieldsAreLaterHops() throws Exception {
    MockHttpServletRequest request = request(PROXY, "URI=" + OPS);
    request.addHeader(ForwardedClientCert.HEADER, "URI=" + GATEWAY);

    Outcome out = run(request, true);

    assertThat(out.caller().spiffeId()).isEqualTo(GATEWAY);
  }

  @Test
  void quotedValuesMayHoldCommasSemicolonsAndEscapedQuotes() throws Exception {
    String header =
        "Hash=\"a,b;c\";Subject=\"CN=gw,O=\\\"Jblink; Ltd\\\",C=BD\";URI=\""
            + GATEWAY
            + "\";DNS=gw.jblink.local";

    Outcome out = run(request(PROXY, header), true);

    assertThat(out.caller().spiffeId()).isEqualTo(GATEWAY);
    assertThat(ForwardedClientCert.lastUri("Subject=\"x,URI=" + OPS + "\";URI=" + GATEWAY))
        .contains(GATEWAY);
  }

  @Test
  void keysAreCaseInsensitive() {
    assertThat(ForwardedClientCert.lastUri("by=x;uri=" + GATEWAY)).contains(GATEWAY);
  }

  @Test
  void anUnknownSpiffeIdIs403() throws Exception {
    Outcome out = run(request(PROXY, "URI=spiffe://jblink.local/stranger"), true);

    assertRefused(out, 403, "AUTH_INSUFFICIENT_PERMISSIONS");
  }

  @Test
  void aKnownSpiffeIdBindsTheCallerAndTheActor() throws Exception {
    Outcome out = run(request("::1", "By=spiffe://jblink.local/ledger;URI=" + OPS), true);

    assertThat(out.response().getStatus()).isEqualTo(200);
    assertThat(out.caller()).isEqualTo(new Caller(OPS, Set.of(Role.OPS_RECON)));
    assertThat(out.actor()).contains(OPS);
    LedgerAuthentication auth = (LedgerAuthentication) out.authentication();
    assertThat(auth.getName()).isEqualTo(OPS);
    assertThat(auth.getPrincipal()).isEqualTo(out.caller());
    assertThat(auth.isAuthenticated()).isTrue();
    assertThat(auth.getAuthorities())
        .extracting(GrantedAuthority::getAuthority)
        .contains("ROLE_OPS_RECON", "reconciliation:*", "transactions:read")
        .doesNotContain(LedgerAuthentication.ROLE_ADMIN, "*:*");
    // The actor is bound only for the rest of the chain.
    assertThat(ActorContext.current()).isEmpty();
  }

  @Test
  void publicPathsAreNotChecked() throws Exception {
    MockHttpServletRequest request = request("10.9.9.9", null);
    request.setMethod("GET");
    request.setRequestURI("/health");

    Outcome out = run(request, true);

    assertThat(out.response().getStatus()).isEqualTo(200);
    assertThat(out.authentication()).isNull();
  }

  @Test
  void withSecureOffAMissingIdentityGoesOnAnonymously() throws Exception {
    Outcome out = run(request(PROXY, null), false);

    assertThat(out.response().getStatus()).isEqualTo(200);
    assertThat(out.authentication()).isNull();
    assertThat(out.actor()).isEmpty();
  }

  private static void assertRefused(Outcome out, int status, String code) throws Exception {
    assertThat(out.passed()).isFalse();
    assertThat(out.response().getStatus()).isEqualTo(status);
    assertThat(out.body()).contains("\"" + code + "\"");
  }

  private static MockHttpServletRequest request(String remoteAddr, @Nullable String xfcc) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/transactions");
    request.setRemoteAddr(remoteAddr);
    if (xfcc != null) {
      request.addHeader(ForwardedClientCert.HEADER, xfcc);
    }
    return request;
  }

  private record Outcome(
      boolean passed,
      @Nullable Authentication authentication,
      Optional<String> actor,
      MockHttpServletResponse response) {

    Caller caller() {
      assertThat(passed).isTrue();
      assertThat(authentication).isInstanceOf(LedgerAuthentication.class);
      return ((LedgerAuthentication) authentication).caller();
    }

    String body() throws Exception {
      return response.getContentAsString();
    }
  }

  private static Outcome run(MockHttpServletRequest request, boolean required) throws Exception {
    ClientCertIdentityFilter filter =
        new ClientCertIdentityFilter(
            PROPERTIES, new ErrorEnvelopeWriter(JsonMapper.builder().build()), required);
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicReference<Boolean> passed = new AtomicReference<>(false);
    AtomicReference<@Nullable Authentication> auth = new AtomicReference<>();
    AtomicReference<Optional<String>> actor = new AtomicReference<>(Optional.empty());
    filter.doFilter(
        request,
        response,
        (req, res) -> {
          passed.set(true);
          auth.set(SecurityContextHolder.getContext().getAuthentication());
          actor.set(ActorContext.current());
        });
    return new Outcome(passed.get(), auth.get(), actor.get(), response);
  }
}
