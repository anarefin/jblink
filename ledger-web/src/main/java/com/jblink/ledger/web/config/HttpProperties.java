package com.jblink.ledger.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * {@code ledger.http.*} (09 §1.1, API-8).
 *
 * @param maxRequestBodySize cap on non-multipart request bodies ({@code
 *     JBLINK_SERVER_MAX_REQUEST_BODY_SIZE_MB}); zero or negative disables it. Multipart uploads are
 *     capped by {@code spring.servlet.multipart.max-file-size} instead.
 */
@ConfigurationProperties("ledger.http")
public record HttpProperties(@DefaultValue("5MB") DataSize maxRequestBodySize) {}
