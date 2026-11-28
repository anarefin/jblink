package com.jblink.ledger.security.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.json.JsonMapper;

/**
 * Walking-skeleton filter chain: {@code GET /} and {@code GET /health} are public (API-7);
 * everything else needs credentials. 401 and 403 are written in the Blnk error envelope (06 §2).
 * The authentication filters (master key, API keys, JWT) arrive with tickets 03-04 and 12.
 *
 * <p>Spring Security's own header writers are off: the web module's security-headers filter runs
 * ahead of this chain and sets the 07 §6 headers on every response, and Spring's defaults would
 * replace {@code Cache-Control: no-store}. CORS stays disabled (07 §6).
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class SecurityConfiguration {

  @Bean
  SecurityFilterChain ledgerSecurityFilterChain(HttpSecurity http, JsonMapper json) {
    ErrorEnvelopeWriter errors = new ErrorEnvelopeWriter(json);
    return http.csrf(AbstractHttpConfigurer::disable)
        .cors(AbstractHttpConfigurer::disable)
        .headers(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(auth ->
            auth.requestMatchers(HttpMethod.GET, "/", "/health", "/actuator/health/**")
                .permitAll()
                .requestMatchers("/error")
                .permitAll()
                .anyRequest()
                .authenticated())
        .exceptionHandling(e ->
            e.authenticationEntryPoint(errors.entryPoint())
                .accessDeniedHandler(errors.accessDeniedHandler()))
        .build();
  }
}
