package com.jblink.ledger.security.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.security.config.LedgerSecurityProperties.CallerEntry;
import com.jblink.ledger.service.domain.Role;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** ADR 0005: {@code ledger.security.*} is validated when bound, so bad configuration fails fast. */
class LedgerSecurityPropertiesTest {

  static final String GATEWAY = "spiffe://jblink.local/gateway";

  @Test
  void bindsTheDocumentedYamlShape() {
    LedgerSecurityProperties p =
        bind(
            Map.of(
                "ledger.security.trusted-proxy-cidrs[0]", "172.30.0.0/24",
                "ledger.security.callers[0].spiffe-id", GATEWAY,
                "ledger.security.callers[0].roles[0]", "poster",
                "ledger.security.callers[0].roles[1]", "reader",
                "ledger.security.callers[1].spiffe-id", "spiffe://jblink.local/ops",
                "ledger.security.callers[1].roles", "ops_recon,admin"));

    assertThat(p.secure()).isTrue();
    assertThat(p.trustedProxyCidrs()).extracting(Cidr::toString).containsExactly("172.30.0.0/24");
    assertThat(p.rolesOf(GATEWAY)).contains(Set.of(Role.POSTER, Role.READER));
    assertThat(p.rolesOf("spiffe://jblink.local/ops")).contains(Set.of(Role.OPS_RECON, Role.ADMIN));
    assertThat(p.rolesOf("spiffe://jblink.local/other")).isEmpty();
    assertThat(p.callers().keySet()).containsExactly(GATEWAY, "spiffe://jblink.local/ops");
  }

  @Test
  void cidrsAreACommaSeparatedListToo() {
    LedgerSecurityProperties p =
        bind(
            Map.of(
                "ledger.security.trusted-proxy-cidrs", "10.0.0.0/8, fd00::/8",
                "ledger.security.callers[0].spiffe-id", GATEWAY,
                "ledger.security.callers[0].roles", "poster"));

    assertThat(p.isTrustedProxy("10.1.2.3")).isTrue();
    assertThat(p.isTrustedProxy("fd12::1")).isTrue();
    assertThat(p.isTrustedProxy("127.0.0.1")).isFalse();
  }

  @Test
  void theDefaultTrustsOnlyLoopback() {
    LedgerSecurityProperties p = new LedgerSecurityProperties(true, null, gateway("poster"));

    assertThat(p.trustedProxyCidrs())
        .extracting(Cidr::toString)
        .containsExactly("127.0.0.1/32", "::1/128");
    assertThat(p.isTrustedProxy("127.0.0.1")).isTrue();
    assertThat(p.isTrustedProxy("::1")).isTrue();
    assertThat(p.isTrustedProxy("0:0:0:0:0:0:0:1")).isTrue();
    assertThat(p.isTrustedProxy("127.0.0.2")).isFalse();
    assertThat(p.isTrustedProxy("10.0.0.1")).isFalse();
    assertThat(p.isTrustedProxy("localhost")).isFalse();
    assertThat(p.isTrustedProxy(null)).isFalse();
  }

  @Test
  void theDefaultAlsoAppliesWhenBoundWithoutCidrs() {
    LedgerSecurityProperties p =
        bind(
            Map.of(
                "ledger.security.callers[0].spiffe-id",
                GATEWAY,
                "ledger.security.callers[0].roles",
                "poster"));

    assertThat(p.isTrustedProxy("127.0.0.1")).isTrue();
    assertThat(p.isTrustedProxy("::1")).isTrue();
  }

  @ParameterizedTest(name = "bad CIDR {0}")
  @ValueSource(
      strings = {
        "172.30.0.0/33",
        "::1/129",
        "172.30.0.0/",
        "172.30.0.0/-1",
        "172.30.0.0/x",
        "172.30.0/24",
        "10/8",
        "proxy.internal/24",
        "localhost",
        "300.1.1.1/32"
      })
  void aBadCidrFailsStartUp(String cidr) {
    assertThatThrownBy(() -> new LedgerSecurityProperties(true, List.of(cidr), gateway("poster")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("trusted-proxy-cidrs");
    assertThatThrownBy(() ->
            bind(
                Map.of(
                    "ledger.security.trusted-proxy-cidrs", cidr,
                    "ledger.security.callers[0].spiffe-id", GATEWAY,
                    "ledger.security.callers[0].roles", "poster")))
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessageContaining("trusted-proxy-cidrs");
  }

  @ParameterizedTest(name = "bad spiffe-id {0}")
  @ValueSource(
      strings = {
        "https://jblink.local/gateway",
        "jblink.local/gateway",
        "spiffe:/jblink.local/gateway",
        "spiffe://",
        "spiffe://jblink.local:8443/gateway",
        "spiffe://user@jblink.local/gateway",
        "spiffe://jblink.local/gateway?x=1",
        "spiffe://jblink.local/gateway#f",
        "spiffe://jblink local/gateway",
        ""
      })
  void aSpiffeIdThatIsNotASpiffeUriFailsStartUp(String spiffeId) {
    assertThatThrownBy(() ->
            new LedgerSecurityProperties(
                true, null, List.of(new CallerEntry(spiffeId, List.of("poster")))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("spiffe-id");
  }

  @Test
  void aMissingSpiffeIdFailsStartUp() {
    assertThatThrownBy(() ->
            new LedgerSecurityProperties(
                true, null, List.of(new CallerEntry(null, List.of("poster")))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("spiffe-id");
  }

  @ParameterizedTest(name = "unknown role {0}")
  @CsvSource({"platform_admin", "tenant_admin", "writer", "''"})
  void anUnknownRoleFailsStartUp(String role) {
    assertThatThrownBy(() -> new LedgerSecurityProperties(true, null, gateway("reader", role)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("unknown role");
  }

  @Test
  void roleNamesAreCaseInsensitive() {
    assertThat(new LedgerSecurityProperties(true, null, gateway("OPS_RECON")).rolesOf(GATEWAY))
        .contains(Set.of(Role.OPS_RECON));
  }

  @Test
  void aCallerWithoutRolesFailsStartUp() {
    assertThatThrownBy(() -> new LedgerSecurityProperties(true, null, gateway()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("roles is empty");
  }

  @Test
  void aDuplicateSpiffeIdFailsStartUp() {
    List<CallerEntry> twice =
        List.of(
            new CallerEntry(GATEWAY, List.of("poster")),
            new CallerEntry(GATEWAY, List.of("reader")));
    assertThatThrownBy(() -> new LedgerSecurityProperties(true, null, twice))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("more than once");
  }

  @Test
  void noCallersFailsStartUp() {
    assertThatThrownBy(() -> new LedgerSecurityProperties(true, null, List.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("callers is empty");
    assertThatThrownBy(() -> new LedgerSecurityProperties(true, null, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("callers is empty");
    assertThatThrownBy(() -> bind(Map.of("ledger.security.secure", "true")))
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessageContaining("callers is empty");
  }

  @Test
  void cidrPrefixesMatchBitByBit() {
    Cidr net = Cidr.parse("172.30.0.0/23");
    assertThat(net.contains("172.30.1.255")).isTrue();
    assertThat(net.contains("172.30.2.0")).isFalse();
    assertThat(Cidr.parse("0.0.0.0/0").contains("8.8.8.8")).isTrue();
    assertThat(Cidr.parse("0.0.0.0/0").contains("::1")).isFalse();
    assertThat(Cidr.parse("2001:db8::/32").contains("2001:db8:ffff::1")).isTrue();
    assertThat(Cidr.parse("2001:db8::/32").contains("2001:db9::1")).isFalse();
    assertThat(Cidr.parse("10.0.0.7").contains("10.0.0.7")).isTrue();
    assertThat(Cidr.parse("10.0.0.7").contains("10.0.0.8")).isFalse();
  }

  private static List<CallerEntry> gateway(String... roles) {
    return List.of(new CallerEntry(GATEWAY, List.of(roles)));
  }

  private static LedgerSecurityProperties bind(Map<String, String> properties) {
    return new Binder(new MapConfigurationPropertySource(properties))
        .bindOrCreate("ledger.security", LedgerSecurityProperties.class);
  }
}
