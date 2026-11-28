package com.jblink.ledger.security.config;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.security.filter.MetricsBearerTokenFilter;
import com.jblink.ledger.security.filter.RequestLoggingFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Operator-facing security (07 §7, 09 §2), kept apart from the tenant API chain in {@link
 * SecurityConfiguration}:
 *
 * <ul>
 *   <li>a filter chain ahead of the API chain for the Prometheus scrape ({@code /metrics}, {@code
 *       /actuator/prometheus}, with any trailing slash or sub-path), guarded only by the metrics
 *       bearer token; tenant credentials play no part there;
 *   <li>a second chain owning the rest of {@code /actuator/**}: the aggregate health, liveness and
 *       readiness probes are anonymous, every other path is 403 in the error envelope;
 *   <li>the request logging filter, which runs inside the API chain (after authentication) and puts
 *       {@code tenant_id} and {@code principal} into the MDC.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MetricsSecurityProperties.class)
public class ObservabilitySecurityConfiguration {

  /**
   * The Prometheus scrape and the queue dashboard, with every variant (trailing slash, sub-paths).
   */
  static final String[] METRICS_PATHS = {
    "/metrics",
    "/metrics/**",
    "/actuator/prometheus",
    "/actuator/prometheus/**",
    // The queue dashboard (09 §2, ticket 14): operator data, same token as the scrape.
    "/actuator/queues",
    "/actuator/queues/**"
  };

  /** The only Actuator paths open to anonymous callers (09 §2 probes). */
  static final String[] ANONYMOUS_HEALTH_PATHS = {
    "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"
  };

  /** After Spring Security's filter ({@code -100}), so the caller is known. */
  static final int REQUEST_LOGGING_ORDER = 0;

  @Bean
  @Order(1)
  SecurityFilterChain metricsSecurityFilterChain(
      HttpSecurity http,
      JsonMapper json,
      LedgerSecurityProperties security,
      MetricsSecurityProperties metrics,
      Environment environment) {
    // secure=false counts only under profile local, as for the API chain (07 §4.1).
    boolean secure = security.secure() || !environment.acceptsProfiles(Profiles.of("local"));
    return operatorDefaults(http.securityMatcher(METRICS_PATHS))
        .addFilterBefore(
            new MetricsBearerTokenFilter(
                new ErrorEnvelopeWriter(json), secure, metrics.metricsBearerToken()),
            AuthorizationFilter.class)
        .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
        .build();
  }

  /**
   * The rest of {@code /actuator/**}. Anything but the health probes is denied whatever credentials
   * are sent: anonymous callers get the same 403 as authenticated ones.
   */
  @Bean
  @Order(2)
  SecurityFilterChain actuatorSecurityFilterChain(HttpSecurity http, JsonMapper json) {
    ErrorEnvelopeWriter errors = new ErrorEnvelopeWriter(json);
    AuthenticationEntryPoint denied =
        (request, response, e) ->
            errors.reject(
                request,
                response,
                ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
                ErrorEnvelopeWriter.INSUFFICIENT_PERMISSIONS);
    return operatorDefaults(http.securityMatcher("/actuator", "/actuator/**"))
        .authorizeHttpRequests(auth ->
            auth.requestMatchers(HttpMethod.GET, ANONYMOUS_HEALTH_PATHS)
                .permitAll()
                .anyRequest()
                .denyAll())
        .exceptionHandling(e ->
            e.authenticationEntryPoint(denied).accessDeniedHandler(errors.accessDeniedHandler()))
        .build();
  }

  @Bean
  FilterRegistrationBean<RequestLoggingFilter> requestLoggingFilter() {
    FilterRegistrationBean<RequestLoggingFilter> registration =
        new FilterRegistrationBean<>(new RequestLoggingFilter());
    registration.setOrder(REQUEST_LOGGING_ORDER);
    return registration;
  }

  /** Stateless, no browser machinery: operator endpoints are machine-to-machine. */
  private static HttpSecurity operatorDefaults(HttpSecurity http) {
    return http.csrf(AbstractHttpConfigurer::disable)
        .cors(AbstractHttpConfigurer::disable)
        .headers(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
  }
}
