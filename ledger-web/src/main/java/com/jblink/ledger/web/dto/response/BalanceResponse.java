package com.jblink.ledger.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A balance (05 §3, Blnk {@code model.Balance}, in its field order). Amounts are JSON numbers
 * (API-4). Only Blnk's {@code omitempty} fields are omitted when empty (API-5): {@code indicator},
 * {@code ledger} and {@code allocation_strategy}; {@code identity_id} is always present, as {@code
 * ""} when unset. {@code precision} is this service's addition (D-15), shown once fixed.
 */
public record BalanceResponse(
    BigInteger balance,
    long version,
    BigInteger inflightBalance,
    BigInteger creditBalance,
    BigInteger inflightCreditBalance,
    BigInteger debitBalance,
    BigInteger inflightDebitBalance,
    String ledgerId,
    String identityId,
    String balanceId,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable String indicator,
    String currency,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Long precision,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable LedgerResponse ledger,
    Instant createdAt,
    Instant inflightExpiresAt,
    Map<String, Object> metaData,
    boolean trackFundLineage,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable String allocationStrategy) {}
