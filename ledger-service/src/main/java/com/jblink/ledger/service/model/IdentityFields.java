package com.jblink.ledger.service.model;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The client-supplied fields of {@code POST /identities} and {@code PUT /identities/{id}} (05 §7).
 * On update, as in Jblink, an empty or absent field keeps its stored value and {@code metaData} is
 * merged. {@code toString} never prints a value (09 §2).
 *
 * @param metaData {@code null} when the request sent none
 */
public record IdentityFields(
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
    @Nullable Map<String, Object> metaData) {

  public IdentityFields {
    metaData = metaData == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }

  @Override
  public String toString() {
    return "IdentityFields[redacted]";
  }
}
