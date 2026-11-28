package com.jblink.ledger.security.config;

import com.jblink.ledger.security.filter.MetricsBearerTokenFilter;
import com.jblink.ledger.security.filter.RequestLoggingFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Operator-facing security (07 §7, 09 §2), kept apart from the tenant API chain in {@link
 * SecurityConfiguration}:
 *
 * <ul>
 *   <li>a filter chain ahead of the API chain for the Prometheus scrape ({@code /metrics}, {@code
 *       /actuator/prometheus}), guarded only by the metrics bearer token; tenant credentials play
 *       no part there;
 *   <li>the request logging filter, which runs inside the API chain (after authentication) and puts
 *       {@code tenant_id} and {@code principal} into the MDC.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MetricsSecurityProperties.class)
public class ObservabilitySecurityConfiguration {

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
    return http.securityMatcher("/metrics", "/actuator/prometheus")
        .csrf(AbstractHttpConfigurer::disable)
        .cors(AbstractHttpConfigurer::disable)
        .headers(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .addFilterBefore(
            new MetricsBearerTokenFilter(
                new ErrorEnvelopeWriter(json), secure, metrics.metricsBearerToken()),
            AuthorizationFilter.class)
        .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
        .build();
  }

  @Bean
  FilterRegistrationBean<RequestLoggingFilter> requestLoggingFilter() {
    FilterRegistrationBean<RequestLoggingFilter> registration =
        new FilterRegistrationBean<>(new RequestLoggingFilter());
    registration.setOrder(REQUEST_LOGGING_ORDER);
    return registration;
  }
}
