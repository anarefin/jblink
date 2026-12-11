package com.jblink.ledger.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A balance (05 §3, Jblink {@code model.Balance}, in its field order). Amounts are JSON numbers
 * (API-4). Only Jblink's {@code omitempty} fields are omitted when empty (API-5): {@code
 * indicator}, {@code ledger} and {@code allocation_strategy}; {@code identity_id} is always
 * present, as {@code ""} when unset. {@code precision} is this service's addition (D-15), shown
 * once fixed. The {@code queued_*} sums (01 §3.2) are present only when {@code with_queued=true}
 * asked for them. An unset {@code inflight_expires_at} is omitted (Q17, D-number in 00-index §4).
 * {@code shard_count} is shown only for a hot balance (jledger 14, D-114); its amounts are the
 * aggregate across shards, and the shards themselves are never shown.
 */
public record BalanceResponse(
    BigInteger balance,
    long version,
    BigInteger inflightBalance,
    BigInteger creditBalance,
    BigInteger inflightCreditBalance,
    BigInteger debitBalance,
    BigInteger inflightDebitBalance,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable BigInteger queuedDebitBalance,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable BigInteger queuedCreditBalance,
    String ledgerId,
    String identityId,
    String balanceId,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable String indicator,
    String currency,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Long precision,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable LedgerResponse ledger,
    Instant createdAt,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Instant inflightExpiresAt,
    Map<String, Object> metaData,
    boolean trackFundLineage,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable String allocationStrategy,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Integer shardCount) {}
