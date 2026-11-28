package com.jblink.ledger.web.dto.request;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /identities} and {@code PUT /identities/{id}} (05 §7, Jblink {@code model.Identity}).
 * Every field is optional, so organisation identities need no personal name. {@code dob} is a date
 * ({@code YYYY-MM-DD}) or an RFC 3339 timestamp, as Jblink sends it. {@code toString} never prints
 * a value: identity bodies must not reach a log line (09 §2).
 */
public record IdentityRequest(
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
    @Nullable String dob,
    @Nullable Map<String, Object> metaData) {

  @Override
  public String toString() {
    return "IdentityRequest[redacted]";
  }
}
