package com.jblink.ledger.security.config;

import com.jblink.ledger.security.filter.ClientCertIdentityFilter;
import com.jblink.ledger.security.filter.GeneratedByFilter;
import com.jblink.ledger.security.filter.RateLimitFilter;
import com.jblink.ledger.security.service.RequestRateLimiter;
import com.jblink.ledger.security.service.ScopeAuthorizationManager;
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
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * The API filter chain (07 §4.1, ADR 0005): the caller's identity from its mTLS client certificate
 * ({@link ClientCertIdentityFilter}), then the per-caller rate limit, then authorization by the
 * central scope table ({@link ScopeAuthorizationManager}, 07 §5), which also requires the admin
 * role for {@code /admin/**}. POST bodies are then stamped with {@code JBLINK_GENERATED_BY}
 * (API-11). {@code GET /}, {@code /health}, {@code /actuator/health/**} and {@code /v3/api-docs/**}
 * are public. 401 and 403 are written in the Jblink error envelope (06 §2) and audited (07 §11).
 *
 * <p>{@code ledger.security.secure=false} lets requests without an identity through only under
 * profile {@code local} (with a start-up warning); under {@code prod} start-up fails, and under any
 * other profile the setting is ignored with a warning. {@code /admin/**} always needs the admin
 * role.
 *
 * <p>Spring Security's own header writers are off: the web module's security-headers filter runs
 * ahead of this chain and sets the 07 §6 headers on every response, and Spring's defaults would
 * replace {@code Cache-Control: no-store}. CORS stays disabled (07 §6).
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableConfigurationProperties({LedgerSecurityProperties.class, RateLimitProperties.class})
public class SecurityConfiguration {

  private static final Logger log = LoggerFactory.getLogger(SecurityConfiguration.class);

  @Bean
  SecurityFilterChain ledgerSecurityFilterChain(
      HttpSecurity http,
      JsonMapper json,
      LedgerSecurityProperties properties,
      RateLimitProperties rateLimits,
      ObjectProvider<RequestRateLimiter> rateLimiter,
      Environment environment) {
    boolean secure = enforceAuthentication(properties, environment);
    ErrorEnvelopeWriter errors = new ErrorEnvelopeWriter(json);
    ScopeAuthorizationManager scopes = new ScopeAuthorizationManager();
    log.info(
        "Callers are identified by mTLS (X-Forwarded-Client-Cert) from {}; {} caller(s)"
            + " configured",
        properties.trustedProxyCidrs(),
        properties.callers().size());
    http.addFilterBefore(
        new ClientCertIdentityFilter(properties, errors, secure),
        AnonymousAuthenticationFilter.class);
    RequestRateLimiter limiter = rateLimiter.getIfAvailable();
    if (limiter != null) {
      // 07 §6: after authentication, since the bucket is the caller's.
      http.addFilterAfter(
          new RateLimitFilter(limiter, rateLimits, json), AnonymousAuthenticationFilter.class);
    }
    return http.csrf(AbstractHttpConfigurer::disable)
        .cors(AbstractHttpConfigurer::disable)
        .headers(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .addFilterAfter(new GeneratedByFilter(), AuthorizationFilter.class)
        .authorizeHttpRequests(auth -> {
          auth.requestMatchers(HttpMethod.GET, "/", "/health", "/actuator/health/**")
              .permitAll()
              .requestMatchers(
                  HttpMethod.GET,
                  ClientCertIdentityFilter.API_DOCS,
                  ClientCertIdentityFilter.API_DOCS + "/**")
              .permitAll()
              .requestMatchers("/error")
              .permitAll()
              // ADR 0005: the scope table requires the admin role here, even when secure=false.
              .requestMatchers("/admin", "/admin/**")
              .access(scopes);
          if (secure) {
            auth.anyRequest().access(scopes);
          } else {
            auth.anyRequest().permitAll();
          }
        })
        .exceptionHandling(e ->
            e.authenticationEntryPoint(errors.entryPoint())
                .accessDeniedHandler(errors.accessDeniedHandler()))
        .build();
  }

  /**
   * Whether caller authentication is on (07 §4.1).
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
          "SECURITY WARNING: ledger.security.secure=false: API authentication is DISABLED"
              + " (profile 'local' only). Never run like this outside a laptop.");
      return false;
    }
    log.warn(
        "ledger.security.secure=false is ignored without profile 'local': authentication stays"
            + " enabled");
    return true;
  }
}
