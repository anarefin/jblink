package com.jblink.ledger.app.config;

import jakarta.validation.constraints.NotBlank;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Fails start-up with a binding validation error when no datasource URL is configured (09 §1). Only
 * the URL is bound: credentials are never part of a validation message.
 */
@Validated
@ConfigurationProperties("spring.datasource")
public record DataSourceRequirement(
    @NotBlank(message = "is required (set SPRING_DATASOURCE_URL or JBLINK_DATA_SOURCE_DNS)")
        @Nullable String url) {}
