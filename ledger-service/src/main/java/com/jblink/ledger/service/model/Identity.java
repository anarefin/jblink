package com.jblink.ledger.service.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * An identity as stored (01 §3.6): a tokenized field holds its token. {@code toString} prints only
 * the id, so an identity never leaks its fields into a log line (09 §2).
 */
public record Identity(
    String identityId,
    @Nullable String identityType,
    @Nullable String firstName,
    @Nullable String lastName,
    @Nullable String otherNames,
    @Nullable String gender,
    @Nullable String emailAddress,
    @Nullable String phoneNumber,
    @Nullable String nationality,
    @Nullable String organizationName,
    @Nullable String category,
    @Nullable String street,
    @Nullable String country,
    @Nullable String state,
    @Nullable String postCode,
    @Nullable String city,
    @Nullable LocalDate dob,
    Instant createdAt,
    Map<String, Object> metaData) {

  public Identity {
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }

  @Override
  public String toString() {
    return "Identity[identityId=" + identityId + "]";
  }
}
