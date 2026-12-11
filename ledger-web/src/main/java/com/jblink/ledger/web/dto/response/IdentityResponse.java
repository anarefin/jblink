package com.jblink.ledger.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * An identity (05 §7) in Jblink's {@code model.Identity} field order. No field is omitempty: an
 * unset text field is {@code ""}; an unset {@code dob} is omitted (Q17). A tokenized field shows
 * its token. {@code toString} never prints a value (09 §2).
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
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Instant dob,
    Instant createdAt,
    Map<String, Object> metaData) {

  @Override
  public String toString() {
    return "IdentityResponse[identityId=" + identityId + "]";
  }
}
