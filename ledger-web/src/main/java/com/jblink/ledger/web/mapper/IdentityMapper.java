package com.jblink.ledger.web.mapper;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.model.Identity;
import com.jblink.ledger.service.model.IdentityFields;
import com.jblink.ledger.web.dto.request.IdentityRequest;
import com.jblink.ledger.web.dto.response.IdentityResponse;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import org.jspecify.annotations.Nullable;

/** Identity DTOs to and from service models (hand-written: flat records). */
public final class IdentityMapper {

  private IdentityMapper() {}

  /**
   * The request's fields.
   *
   * @throws ValidationException {@code IDT_VALIDATION_ERROR} for a {@code dob} that is neither a
   *     date nor a timestamp (the value is not echoed)
   */
  public static IdentityFields toModel(IdentityRequest request) {
    return new IdentityFields(
        request.identityType(),
        request.firstName(),
        request.lastName(),
        request.otherNames(),
        request.gender(),
        request.emailAddress(),
        request.phoneNumber(),
        request.nationality(),
        request.organizationName(),
        request.category(),
        request.street(),
        request.country(),
        request.state(),
        request.postCode(),
        request.city(),
        dob(request.dob()),
        request.metaData());
  }

  public static IdentityResponse toResponse(Identity identity) {
    LocalDate dob = identity.dob();
    return new IdentityResponse(
        identity.identityId(),
        text(identity.identityType()),
        text(identity.organizationName()),
        text(identity.category()),
        text(identity.firstName()),
        text(identity.lastName()),
        text(identity.otherNames()),
        text(identity.gender()),
        text(identity.emailAddress()),
        text(identity.phoneNumber()),
        text(identity.nationality()),
        text(identity.street()),
        text(identity.country()),
        text(identity.state()),
        text(identity.postCode()),
        text(identity.city()),
        dob == null ? BalanceMapper.GO_ZERO_TIME : dob.atStartOfDay(ZoneOffset.UTC).toInstant(),
        identity.createdAt(),
        identity.metaData());
  }

  private static String text(@Nullable String value) {
    return value == null ? "" : value;
  }

  /** Go's zero time (Jblink's unset {@code dob}) and an empty string both mean no date. */
  private static @Nullable LocalDate dob(@Nullable String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String value = raw.trim();
    try {
      LocalDate date =
          value.length() == 10
              ? LocalDate.parse(value)
              : OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
      return date.getYear() == 1 && date.getDayOfYear() == 1 ? null : date;
    } catch (DateTimeParseException e) {
      throw new ValidationException(
          ErrorCode.IDT_VALIDATION_ERROR,
          "dob must be a date (YYYY-MM-DD) or an RFC 3339 timestamp");
    }
  }
}
