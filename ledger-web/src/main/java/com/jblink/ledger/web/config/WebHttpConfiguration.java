package com.jblink.ledger.web.config;

import com.jblink.ledger.web.filter.RequestIdFilter;
import com.jblink.ledger.web.filter.RequestSizeLimitFilter;
import com.jblink.ledger.web.filter.SecurityHeadersFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import tools.jackson.databind.json.JsonMapper;

/**
 * Servlet filters that run ahead of Spring Security (07 §4.1, §6), in this order:
 *
 * <ol>
 *   <li>{@link RequestIdFilter}, so every later log line and every response carries the ID;
 *   <li>{@link SecurityHeadersFilter}, so every response, including a 413 from the next filter or a
 *       401 from Spring Security, carries the 07 §6 headers;
 *   <li>{@link RequestSizeLimitFilter}, so an oversized body is refused before authentication or
 *       any controller reads it.
 * </ol>
 *
 * The spec's chain diagram lists the size limit before the headers filter; the headers go first
 * here because the ticket requires them on the 413 response too.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(HttpProperties.class)
public class WebHttpConfiguration {

  static final int REQUEST_ID_ORDER = Ordered.HIGHEST_PRECEDENCE;
  static final int SECURITY_HEADERS_ORDER = Ordered.HIGHEST_PRECEDENCE + 10;
  static final int REQUEST_SIZE_ORDER = Ordered.HIGHEST_PRECEDENCE + 20;

  @Bean
  FilterRegistrationBean<RequestIdFilter> requestIdFilter() {
    FilterRegistrationBean<RequestIdFilter> registration =
        new FilterRegistrationBean<>(new RequestIdFilter());
    registration.setOrder(REQUEST_ID_ORDER);
    return registration;
  }

  @Bean
  FilterRegistrationBean<SecurityHeadersFilter> securityHeadersFilter() {
    FilterRegistrationBean<SecurityHeadersFilter> registration =
        new FilterRegistrationBean<>(new SecurityHeadersFilter());
    registration.setOrder(SECURITY_HEADERS_ORDER);
    return registration;
  }

  @Bean
  FilterRegistrationBean<RequestSizeLimitFilter> requestSizeLimitFilter(
      HttpProperties properties, JsonMapper json) {
    FilterRegistrationBean<RequestSizeLimitFilter> registration =
        new FilterRegistrationBean<>(
            new RequestSizeLimitFilter(properties.maxRequestBodySize().toBytes(), json));
    registration.setOrder(REQUEST_SIZE_ORDER);
    return registration;
  }
}
