package com.jblink.ledger.web.dto.response;

import java.time.Instant;
import java.util.Map;

/**
 * An identity (05 §7) in Jblink's {@code model.Identity} field order. No field is omitempty: an
 * unset text field is {@code ""} and an unset {@code dob} is Go's zero time. A tokenized field
 * shows its token. {@code toString} never prints a value (09 §2).
 */
public record IdentityResponse(
    String identityId,
    String identityType,
    String organizationName,
    String category,
    String firstName,
    String lastName,
    String otherNames,
    String gender,
    String emailAddress,
    String phoneNumber,
    String nationality,
    String street,
    String country,
    String state,
    String postCode,
    String city,
    Instant dob,
    Instant createdAt,
    Map<String, Object> metaData) {

  @Override
  public String toString() {
    return "IdentityResponse[identityId=" + identityId + "]";
  }
}
