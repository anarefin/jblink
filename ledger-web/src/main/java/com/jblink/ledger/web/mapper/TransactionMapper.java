package com.jblink.ledger.web.mapper;

import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.web.dto.request.RecordTransactionRequest;
import com.jblink.ledger.web.dto.response.TransactionResponse;
import com.jblink.ledger.web.validation.RecordTransactionValidator;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** {@code POST /transactions} in and out (05 §6.1, §6.2); requests are validated first. */
public final class TransactionMapper {

  static final String INFLIGHT = "inflight";

  private TransactionMapper() {}

  public static NewTransaction toModel(RecordTransactionRequest r) {
    BigDecimal amount = r.amount();
    BigDecimal precise = r.preciseAmount();
    BigDecimal precision = r.precision();
    BigDecimal overdraftLimit = r.overdraftLimit();
    Map<String, Object> metaData = r.metaData();
    return new NewTransaction(
        // Go's zero value: amount 0 means "not sent".
        amount == null || amount.signum() == 0 ? null : amount,
        precise == null ? null : preciseAmount(precise),
        precision == null ? 0 : precision.longValueExact(),
        Objects.requireNonNull(r.reference()),
        Objects.requireNonNull(r.description()),
        Objects.requireNonNull(r.currency()),
        Objects.requireNonNull(r.source()),
        Objects.requireNonNull(r.destination()),
        Boolean.TRUE.equals(r.allowOverdraft()),
        overdraftLimit == null || overdraftLimit.signum() == 0 ? BigDecimal.ZERO : overdraftLimit,
        Boolean.TRUE.equals(r.inflight()),
        Boolean.TRUE.equals(r.atomic()),
        Boolean.TRUE.equals(r.skipQueue()),
        instant(r.effectiveDate()),
        instant(r.scheduledFor()),
        instant(r.inflightExpiryDate()),
        instant(r.inflightCommitDate()),
        metaData == null ? Map.of() : metaData);
  }

  /**
   * 05 §6.2 and Blnk {@code transformTransaction} ({@code api/transactions.go:45}): {@code
   * meta_data.inflight} is lifted into the top-level field and removed from {@code meta_data}; an
   * empty {@code meta_data} is then omitted.
   */
  public static TransactionResponse toResponse(Transaction t) {
    Map<String, Object> meta = new LinkedHashMap<>(t.metaData());
    boolean inflight = t.inflight() || Boolean.TRUE.equals(meta.get(INFLIGHT));
    if (Boolean.TRUE.equals(meta.get(INFLIGHT))) {
      meta.remove(INFLIGHT);
    }
    BigDecimal overdraftLimit = t.overdraftLimit();
    return new TransactionResponse(
        t.preciseAmount(),
        t.amount(),
        t.amountString(),
        t.precision(),
        overdraftLimit == null || overdraftLimit.signum() == 0 ? BigDecimal.ZERO : overdraftLimit,
        t.transactionId(),
        orEmpty(t.parentTransaction()),
        t.source(),
        t.destination(),
        t.reference(),
        t.currency(),
        t.description(),
        t.status().name(),
        orEmpty(t.hash()),
        t.allowOverdraft(),
        inflight,
        t.skipQueue(),
        t.atomic(),
        t.createdAt(),
        t.effectiveDate(),
        t.scheduledFor(),
        t.inflightExpiryDate(),
        t.inflightCommitDate(),
        meta.isEmpty() ? null : meta);
  }

  /**
   * At most {@link Money#MAX_INTEGER_DIGITS} digits ({@code NUMERIC(78,0)}), checked before the
   * {@link BigInteger} is built so an unvalidated {@code 1e999999999} cannot expand.
   */
  private static BigInteger preciseAmount(BigDecimal precise) {
    if (!Money.isBounded(precise) || Money.integerDigits(precise) > Money.MAX_INTEGER_DIGITS) {
      throw new IllegalArgumentException("unvalidated precise_amount");
    }
    return precise.signum() == 0
        ? BigInteger.ZERO
        : precise.stripTrailingZeros().toBigIntegerExact();
  }

  private static @Nullable Instant instant(@Nullable String value) {
    if (value == null || value.isEmpty()) {
      return null;
    }
    OffsetDateTime parsed = RecordTransactionValidator.parseDate(value);
    if (parsed == null) {
      throw new IllegalArgumentException("unvalidated date");
    }
    return parsed.toInstant();
  }

  private static String orEmpty(@Nullable String value) {
    return value == null ? "" : value;
  }
}
