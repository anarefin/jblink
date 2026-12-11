package com.jblink.ledger.web.mapper;

import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.QueuedAmounts;
import com.jblink.ledger.web.dto.request.CreateBalanceRequest;
import com.jblink.ledger.web.dto.response.BalanceResponse;
import com.jblink.ledger.web.validation.CreateBalanceValidator;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Balance DTOs to and from service models (hand-written: flat records). */
public final class BalanceMapper {

  private static final String DEFAULT_STRATEGY = "FIFO";

  private BalanceMapper() {}

  /**
   * A request that passed {@link CreateBalanceValidator}: trimmed, uppercased, 0 precision unset.
   */
  public static NewBalance toModel(CreateBalanceRequest request) {
    String strategy = CreateBalanceValidator.normalizeStrategy(request.allocationStrategy());
    Map<String, Object> metaData = request.metaData();
    return new NewBalance(
        Objects.requireNonNull(request.ledgerId(), "ledger_id"),
        Objects.requireNonNull(request.currency(), "currency"),
        CreateBalanceValidator.trimToNull(request.identityId()),
        precision(request.precision()),
        CreateBalanceValidator.trimToNull(request.indicator()),
        Boolean.TRUE.equals(request.trackFundLineage()),
        strategy == null ? DEFAULT_STRATEGY : strategy,
        metaData == null ? Map.of() : metaData,
        shardCount(request.hot()));
  }

  /** {@code hot} absent: not hot; {@code hot: {}}: the default 32 shards (D-114). */
  private static @Nullable Integer shardCount(CreateBalanceRequest.@Nullable Hot hot) {
    if (hot == null) {
      return null;
    }
    BigDecimal count = hot.shardCount();
    return count == null
        ? NewBalance.DEFAULT_SHARD_COUNT
        : Objects.requireNonNull(CreateBalanceValidator.shardCount(count), "validated");
  }

  public static BalanceResponse toResponse(Balance b) {
    return toResponse(b, null);
  }

  /** {@link #toResponse(Balance)} with the {@code queued_*} sums when {@code queued} is given. */
  public static BalanceResponse toResponse(Balance b, @Nullable QueuedAmounts queued) {
    Ledger ledger = b.ledger();
    String identityId = b.identityId();
    return new BalanceResponse(
        b.balance(),
        b.version(),
        b.inflightBalance(),
        b.creditBalance(),
        b.inflightCreditBalance(),
        b.debitBalance(),
        b.inflightDebitBalance(),
        queued == null ? null : queued.queuedDebitBalance(),
        queued == null ? null : queued.queuedCreditBalance(),
        b.ledgerId(),
        identityId == null ? "" : identityId,
        b.balanceId(),
        b.indicator(),
        b.currency(),
        b.precision(),
        ledger == null ? null : LedgerMapper.toResponse(ledger),
        b.createdAt(),
        b.inflightExpiresAt(),
        b.metaData(),
        b.trackFundLineage(),
        b.allocationStrategy(),
        b.shardCount());
  }

  private static @Nullable Long precision(@Nullable BigDecimal precision) {
    return precision == null || precision.signum() == 0 ? null : precision.longValueExact();
  }
}
