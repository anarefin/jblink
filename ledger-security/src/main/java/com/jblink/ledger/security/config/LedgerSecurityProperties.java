package com.jblink.ledger.security.config;

import com.jblink.ledger.service.domain.Role;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.security.*} (ADR 0005): who may call the ledger. Callers are identified only by
 * mTLS. A proxy in front of the ledger (Istio's Envoy sidecar, or the Envoy container in docker
 * compose) terminates mTLS and forwards the verified client certificate in {@code
 * X-Forwarded-Client-Cert}; the ledger maps the certificate's SPIFFE ID to roles.
 *
 * <pre>{@code
 * ledger:
 *   security:
 *     trusted-proxy-cidrs: [172.30.0.0/24]
 *     callers:
 *       - spiffe-id: spiffe://jblink.local/gateway
 *         roles: [poster, reader]
 * }</pre>
 *
 * Everything is validated when the properties are bound, so a bad configuration fails start-up: a
 * CIDR that is not an IP literal with a prefix in range, a {@code spiffe-id} that is not a {@code
 * spiffe://} URI, an unknown role name, a {@code spiffe-id} listed twice, or no callers at all.
 */
@ConfigurationProperties("ledger.security")
public final class LedgerSecurityProperties {

  /** The {@code trusted-proxy-cidrs} default: the sidecar on the loopback interface. */
  public static final List<String> DEFAULT_TRUSTED_PROXY_CIDRS = List.of("127.0.0.1/32", "::1/128");

  /**
   * One configured caller.
   *
   * @param spiffeId the SPIFFE ID in the caller's client certificate, e.g. {@code
   *     spiffe://jblink.local/gateway}
   * @param roles role names: {@code poster}, {@code reader}, {@code ops_recon}, {@code admin}
   */
  public record CallerEntry(@Nullable String spiffeId, @Nullable List<String> roles) {}

  private final boolean secure;
  private final List<Cidr> trustedProxyCidrs;
  private final Map<String, Set<Role>> callers;

  /**
   * @param secure {@code JBLINK_SERVER_SECURE}; {@code false} lets requests without a caller
   *     identity through, and is honoured only under profile {@code local} (start-up fails under
   *     {@code prod})
   * @param trustedProxyCidrs {@code JBLINK_TRUSTED_PROXY_CIDRS}: the addresses of the mTLS proxy;
   *     {@code X-Forwarded-Client-Cert} is believed only from a remote address inside one of them
   * @param callers the SPIFFE IDs allowed in, with their roles; at least one
   */
  public LedgerSecurityProperties(
      @DefaultValue("true") boolean secure,
      @DefaultValue({"127.0.0.1/32", "::1/128"}) @Nullable List<String> trustedProxyCidrs,
      @Nullable List<CallerEntry> callers) {
    this.secure = secure;
    this.trustedProxyCidrs =
        parseCidrs(trustedProxyCidrs == null ? DEFAULT_TRUSTED_PROXY_CIDRS : trustedProxyCidrs);
    this.callers = parseCallers(callers == null ? List.of() : callers);
  }

  public boolean secure() {
    return secure;
  }

  /** The proxy networks whose {@code X-Forwarded-Client-Cert} is believed. */
  public List<Cidr> trustedProxyCidrs() {
    return trustedProxyCidrs;
  }

  /** Every configured SPIFFE ID with its roles, in configuration order. */
  public Map<String, Set<Role>> callers() {
    return callers;
  }

  /** The roles of {@code spiffeId}; empty when it is not a configured caller. */
  public Optional<Set<Role>> rolesOf(String spiffeId) {
    return Optional.ofNullable(callers.get(spiffeId));
  }

  /** Whether the IP literal {@code remoteAddr} is inside a trusted proxy network. */
  public boolean isTrustedProxy(@Nullable String remoteAddr) {
    return remoteAddr != null && trustedProxyCidrs.stream().anyMatch(c -> c.contains(remoteAddr));
  }

  /**
   * Whether {@code value} is a well-formed SPIFFE ID: {@code spiffe://<trust-domain>[/<path>]}, a
   * parseable URI with a host and no port, user info, query or fragment.
   */
  public static boolean isSpiffeId(@Nullable String value) {
    if (value == null || !value.startsWith("spiffe://")) {
      return false;
    }
    try {
      URI uri = new URI(value);
      return "spiffe".equals(uri.getScheme())
          && uri.getHost() != null
          && uri.getRawAuthority() != null
          && uri.getRawAuthority().equals(uri.getHost())
          && uri.getRawQuery() == null
          && uri.getRawFragment() == null;
    } catch (URISyntaxException e) {
      return false;
    }
  }

  private static List<Cidr> parseCidrs(List<String> values) {
    List<Cidr> out = new ArrayList<>();
    for (String value : values) {
      if (value == null || value.isBlank()) {
        continue;
      }
      try {
        out.add(Cidr.parse(value));
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException(
            "ledger.security.trusted-proxy-cidrs: " + e.getMessage());
      }
    }
    return List.copyOf(out);
  }

  private static Map<String, Set<Role>> parseCallers(List<CallerEntry> entries) {
    if (entries.isEmpty()) {
      throw new IllegalArgumentException(
          "ledger.security.callers is empty: configure at least one spiffe-id with its roles");
    }
    Map<String, Set<Role>> out = new LinkedHashMap<>();
    for (int i = 0; i < entries.size(); i++) {
      CallerEntry entry = entries.get(i);
      String where = "ledger.security.callers[" + i + "]";
      String spiffeId = entry == null ? null : entry.spiffeId();
      if (spiffeId == null || !isSpiffeId(spiffeId.strip())) {
        throw new IllegalArgumentException(
            where + ".spiffe-id must be a spiffe:// URI, got '" + spiffeId + "'");
      }
      spiffeId = spiffeId.strip();
      List<String> names = entry.roles() == null ? List.of() : entry.roles();
      if (names.isEmpty()) {
        throw new IllegalArgumentException(where + ".roles is empty for " + spiffeId);
      }
      Set<Role> roles = EnumSet.noneOf(Role.class);
      for (String name : names) {
        roles.add(
            Role.fromWireName(name == null ? "" : name)
                .orElseThrow(() ->
                    new IllegalArgumentException(
                        where
                            + ".roles: unknown role '"
                            + name
                            + "' (known: "
                            + java.util.Arrays.stream(Role.values()).map(Role::wireName).toList()
                            + ")")));
      }
      if (out.putIfAbsent(spiffeId, Set.copyOf(roles)) != null) {
        throw new IllegalArgumentException(
            "ledger.security.callers lists " + spiffeId + " more than once");
      }
    }
    return java.util.Collections.unmodifiableMap(out);
  }

  @Override
  public String toString() {
    return "LedgerSecurityProperties[secure="
        + secure
        + ", trustedProxyCidrs="
        + trustedProxyCidrs
        + ", callers="
        + callers.keySet()
        + "]";
  }
}
