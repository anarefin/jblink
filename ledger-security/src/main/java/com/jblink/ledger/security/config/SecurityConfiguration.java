package com.jblink.ledger.security.config;

import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.security.filter.AuthFailureRateLimitFilter;
import com.jblink.ledger.security.filter.CredentialAuthenticationFilter;
import com.jblink.ledger.security.filter.GatewayAuthenticationFilter;
import com.jblink.ledger.security.filter.GeneratedByFilter;
import com.jblink.ledger.security.filter.RateLimitFilter;
import com.jblink.ledger.security.filter.TenantBindingFilter;
import com.jblink.ledger.security.service.ApiKeyAuthenticator;
import com.jblink.ledger.security.service.ApiKeyCache;
import com.jblink.ledger.security.service.JwtCallerConverter;
import com.jblink.ledger.security.service.RequestRateLimiter;
import com.jblink.ledger.security.service.ScopeAuthorizationManager;
import com.jblink.ledger.service.ApiKeyService;
import com.jblink.ledger.service.TenantService;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * The 07 §4.1 filter chain: credentials ({@code X-Platform-Key}, {@code X-Jblink-Key} master keys),
 * then tenant binding, then authorization. {@code /}, {@code /health} and {@code
 * /actuator/health/**} are public; {@code /admin/**} needs the platform admin; everything else a
 * tenant credential allowed by the central scope table ({@link ScopeAuthorizationManager}, 07 §5).
 * POST bodies sent with an API key are then stamped with {@code JBLINK_GENERATED_BY} (API-11). 401
 * and 403 are written in the Jblink error envelope (06 §2) and audited (07 §11).
 *
 * <p>{@code ledger.security.secure=false} opens the tenant API only under profile {@code local}
 * (with a start-up warning); under {@code prod} start-up fails, and under any other profile the
 * setting is ignored with a warning. {@code /admin/**} always needs the platform admin.
 *
 * <p>Spring Security's own header writers are off: the web module's security-headers filter runs
 * ahead of this chain and sets the 07 §6 headers on every response, and Spring's defaults would
 * replace {@code Cache-Control: no-store}. CORS stays disabled (07 §6).
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableConfigurationProperties({
  LedgerSecurityProperties.class,
  JwtProperties.class,
  RateLimitProperties.class
})
public class SecurityConfiguration {

  private static final Logger log = LoggerFactory.getLogger(SecurityConfiguration.class);

  /** Jledger 12: on-demand self-reconciliation, open to the tenant admin as well. */
  static final String SELF_RECON_RUN = "/admin/self-recon/run";

  /** API-key verification (07 §4.3); without a Redis-backed cache every request hits the DB. */
  @Bean
  ApiKeyAuthenticator apiKeyAuthenticator(
      ApiKeyService apiKeys,
      TenantService tenants,
      ObjectProvider<ApiKeyCache> cache,
      ObjectProvider<Clock> clock) {
    return new ApiKeyAuthenticator(
        apiKeys,
        tenants,
        cache.getIfAvailable(ApiKeyCache::none),
        clock.getIfAvailable(Clock::systemUTC));
  }

  @Bean
  SecurityFilterChain ledgerSecurityFilterChain(
      HttpSecurity http,
      JsonMapper json,
      TenantService tenants,
      ApiKeyAuthenticator apiKeys,
      LedgerSecurityProperties properties,
      JwtProperties jwtProperties,
      RateLimitProperties rateLimits,
      ObjectProvider<RequestRateLimiter> rateLimiter,
      ObjectProvider<Clock> clock,
      Environment environment) {
    boolean secure = enforceAuthentication(properties, environment);
    boolean gateway = properties.authMode() == LedgerSecurityProperties.AuthMode.GATEWAY;
    if (gateway) {
      requireStrongGatewaySecret(properties.gatewaySharedSecret(), environment);
      log.warn(
          "ledger.security.auth-mode=gateway: the ledger verifies no credential and trusts the"
              + " X-Jblink-Tenant / -Subject / -Roles / -Scopes headers (jledger 19, D-119.1);"
              + " X-Platform-Key and X-Jblink-Key are ignored."
              + " Make it reachable only through the gateway{}.",
          properties.gatewaySharedSecret() == null || properties.gatewaySharedSecret().isBlank()
              ? " (no gateway shared secret is set)"
              : "");
    }
    ErrorEnvelopeWriter errors = new ErrorEnvelopeWriter(json);
    JwtDecoder decoder = LedgerJwtDecoders.create(environment).orElse(null);
    if (decoder != null) {
      // 07 §4.2: only when issuer-uri or jwk-set-uri is configured; issuer and audience enforced.
      http.oauth2ResourceServer(o ->
          o.bearerTokenResolver(publicPathsIgnored())
              .authenticationEntryPoint(errors.bearerEntryPoint())
              .jwt(j ->
                  j.decoder(decoder)
                      .jwtAuthenticationConverter(new JwtCallerConverter(tenants, jwtProperties))));
    }
    RequestRateLimiter limiter = rateLimiter.getIfAvailable();
    if (limiter != null) {
      // 07 §6: after every authentication filter, since the bucket is the caller's.
      http.addFilterAfter(
          new RateLimitFilter(
              limiter, tenants, rateLimits, json, clock.getIfAvailable(Clock::systemUTC)),
          AnonymousAuthenticationFilter.class);
      // 07 §4.1: refused credentials are limited per address before any filter checks one. In
      // gateway mode (D-119.1) all traffic comes from the gateway's few addresses, so only
      // refusals of the gateway shared secret (requests that bypassed the gateway) are charged.
      rateLimits
          .authFailures()
          .rateLimit()
          .ifPresent(authFailures ->
              http.addFilterBefore(
                  new AuthFailureRateLimitFilter(
                      limiter,
                      authFailures,
                      json,
                      gateway
                          ? AuthFailureRateLimitFilter.Mode.CHARGE_REFUSALS
                          : AuthFailureRateLimitFilter.Mode.RESERVE),
                  BearerTokenAuthenticationFilter.class));
    }
    if (gateway) {
      http.addFilterBefore(
          new GatewayAuthenticationFilter(tenants, errors, properties.gatewaySharedSecret()),
          AnonymousAuthenticationFilter.class);
    } else {
      http.addFilterBefore(
          new CredentialAuthenticationFilter(
              tenants, apiKeys, errors, properties.platformAdminKey()),
          AnonymousAuthenticationFilter.class);
    }
    return http.csrf(AbstractHttpConfigurer::disable)
        .cors(AbstractHttpConfigurer::disable)
        .headers(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .addFilterBefore(new TenantBindingFilter(errors), AuthorizationFilter.class)
        .addFilterAfter(new GeneratedByFilter(), AuthorizationFilter.class)
        .authorizeHttpRequests(auth -> {
          auth.requestMatchers(HttpMethod.GET, "/", "/health", "/actuator/health/**")
              .permitAll()
              .requestMatchers(
                  HttpMethod.GET,
                  CredentialAuthenticationFilter.API_DOCS,
                  CredentialAuthenticationFilter.API_DOCS + "/**")
              .permitAll()
              .requestMatchers("/error")
              .permitAll()
              // Jledger 12 (D-112.2): the tenant admin runs its own self-reconciliation; the
              // controller refuses API keys. The only /admin route a tenant credential reaches.
              .requestMatchers(HttpMethod.POST, SELF_RECON_RUN)
              .hasAnyAuthority(
                  LedgerAuthentication.ROLE_PLATFORM_ADMIN, LedgerAuthentication.ROLE_TENANT)
              .requestMatchers("/admin", "/admin/**")
              .hasAuthority(LedgerAuthentication.ROLE_PLATFORM_ADMIN);
          if (secure) {
            auth.anyRequest().access(new ScopeAuthorizationManager());
          } else {
            auth.anyRequest().permitAll();
          }
        })
        .exceptionHandling(e ->
            e.authenticationEntryPoint(errors.entryPoint())
                .accessDeniedHandler(errors.accessDeniedHandler()))
        .build();
  }

  /** The shortest gateway shared secret accepted (D-119.1). */
  static final int MIN_GATEWAY_SECRET_CHARS = 16;

  /**
   * Gateway mode fails closed (D-119.1): it needs a gateway shared secret of at least {@value
   * #MIN_GATEWAY_SECRET_CHARS} characters, so headers from a caller that bypassed the gateway are
   * refused. Only profile {@code local} may run without one (with a warning).
   *
   * @throws IllegalStateException when the secret is missing (outside {@code local}) or shorter
   */
  static void requireStrongGatewaySecret(@Nullable String secret, Environment environment) {
    if (secret == null || secret.isBlank()) {
      if (!environment.acceptsProfiles(Profiles.of("local"))) {
        throw new IllegalStateException(
            "ledger.security.auth-mode=gateway requires ledger.security.gateway-shared-secret"
                + " (JBLINK_GATEWAY_SHARED_SECRET); only profile 'local' may omit it");
      }
      log.warn(
          "SECURITY WARNING: gateway mode without a gateway shared secret (profile 'local' only):"
              + " anyone who reaches the ledger can claim any tenant.");
      return;
    }
    if (secret.strip().length() < MIN_GATEWAY_SECRET_CHARS) {
      throw new IllegalStateException(
          "ledger.security.gateway-shared-secret must be at least "
              + MIN_GATEWAY_SECRET_CHARS
              + " characters");
    }
  }

  /** Public paths (07 §4.1) ignore bearer tokens too, so a stale token never breaks a probe. */
  private static BearerTokenResolver publicPathsIgnored() {
    DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
    return request ->
        CredentialAuthenticationFilter.isPublicPath(request) ? null : delegate.resolve(request);
  }

  /**
   * Whether tenant authentication is on (07 §4.1).
   *
   * @throws IllegalStateException when {@code secure=false} under profile {@code prod}
   */
  static boolean enforceAuthentication(
      LedgerSecurityProperties properties, Environment environment) {
    if (properties.secure()) {
      return true;
    }
    if (environment.acceptsProfiles(Profiles.of("prod"))) {
      throw new IllegalStateException(
          "ledger.security.secure=false is not allowed with profile 'prod' (07 §4.1)");
    }
    if (environment.acceptsProfiles(Profiles.of("local"))) {
      log.warn(
          "SECURITY WARNING: ledger.security.secure=false: tenant API authentication is DISABLED"
              + " (profile 'local' only). Never run like this outside a laptop.");
      return false;
    }
    log.warn(
        "ledger.security.secure=false is ignored without profile 'local': authentication stays"
            + " enabled");
    return true;
  }
}
