package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.repository.BalanceShardRepository;
import com.jblink.ledger.persistence.repository.BalanceShardRepository.ShardRow;
import com.jblink.ledger.service.domain.BalanceAmounts;
import com.jblink.ledger.service.domain.ShardAllocation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes a change to a hot balance (jledger 14, Q12, D-114) inside the caller's database
 * transaction. The writers (TransactionWriter, InflightActionWriter, QueuedBatchWriter) compute the
 * balance's new amounts from its aggregate as usual; this applies the difference to the shards:
 *
 * <ol>
 *   <li>the whole change to shard {@code h = hash(routing id) % n}, if that shard can take it on
 *       its own (inflight sums stay non-negative and, for a debit, available stays non-negative);
 *   <li>otherwise to shard {@code h + 1};
 *   <li>otherwise every shard is locked in shard order and {@link ShardAllocation} spreads the
 *       change, drawing on the aggregate (an overdraft only once every shard is drained).
 * </ol>
 *
 * The balance row itself is not written (except once, to fix its precision), so concurrent postings
 * to different shards do not wait on one row. Funds were checked on the aggregate by the caller;
 * the {@code balance_shards_guard_floor} trigger re-checks the floor on the aggregate.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class HotBalanceWriter {

  private final BalanceShardRepository shards;

  public HotBalanceWriter(BalanceShardRepository shards) {
    this.shards = shards;
  }

  /** Whether {@code b} is hot, i.e. must be written through {@link #write}. */
  public static boolean isHot(BalanceEntity b) {
    return b.getShardCount() != null;
  }

  /**
   * Moves hot balance {@code b} from {@code before} (its aggregate as loaded) to {@code after}.
   *
   * @param routingId the transaction id whose hash picks the first shard
   * @param precision the precision to fix when the balance has none yet, or {@code null}
   */
  public void write(
      BalanceEntity b,
      BalanceAmounts before,
      BalanceAmounts after,
      String routingId,
      @Nullable Long precision) {
    int n = Objects.requireNonNull(b.getShardCount(), "not a hot balance");
    String id = b.getBalanceId();
    if (precision != null && b.getPrecision() == null) {
      long stored = shards.fixPrecision(id, precision);
      if (stored != precision) {
        throw new ValidationException(
            ErrorCode.TXN_VALIDATION_ERROR,
            "precision mismatch: transaction precision %d does not match balance %s precision %d"
                .formatted(precision, id, stored));
      }
    }
    BalanceAmounts delta =
        new BalanceAmounts(
            after.creditBalance().subtract(before.creditBalance()),
            after.debitBalance().subtract(before.debitBalance()),
            after.inflightCreditBalance().subtract(before.inflightCreditBalance()),
            after.inflightDebitBalance().subtract(before.inflightDebitBalance()));
    if (delta.equals(BalanceAmounts.EMPTY)) {
      return;
    }
    int h = ShardAllocation.startShard(routingId, n);
    if (tryShard(id, h, delta) || tryShard(id, (h + 1) % n, delta)) {
      return;
    }
    List<ShardRow> locked = shards.lockAll(id);
    List<BalanceAmounts> current = new ArrayList<>(locked.size());
    for (ShardRow s : locked) {
      current.add(
          new BalanceAmounts(
              s.creditBalance(),
              s.debitBalance(),
              s.inflightCreditBalance(),
              s.inflightDebitBalance()));
    }
    Map<Integer, BalanceAmounts> changed;
    try {
      changed = ShardAllocation.allocate(current, h, delta);
    } catch (IllegalStateException e) {
      throw new ConflictException(
          ErrorCode.GEN_CONFLICT,
          "balance with ID '%s' changed while it was being written; retry".formatted(id),
          null,
          e);
    }
    // Under the lock nothing can change the shards, but the write is version-checked anyway, as
    // every balance amount write is (D-107).
    for (Map.Entry<Integer, BalanceAmounts> e : changed.entrySet()) {
      BalanceAmounts a = e.getValue();
      int rows =
          shards.write(
              id,
              e.getKey(),
              locked.get(e.getKey()).version(),
              a.creditBalance(),
              a.debitBalance(),
              a.inflightCreditBalance(),
              a.inflightDebitBalance());
      if (rows == 0) {
        throw new ConflictException(
            ErrorCode.GEN_CONFLICT,
            "Optimistic locking failure: a shard of balance with ID '%s' was updated by another"
                    .formatted(id)
                + " transaction");
      }
    }
  }

  private boolean tryShard(String id, int shard, BalanceAmounts d) {
    return shards.tryApply(
            id,
            shard,
            d.creditBalance(),
            d.debitBalance(),
            d.inflightCreditBalance(),
            d.inflightDebitBalance())
        == 1;
  }

  /** {@code b}'s loaded aggregate. */
  static BalanceAmounts amounts(BalanceEntity b) {
    return new BalanceAmounts(
        b.getCreditBalance(),
        b.getDebitBalance(),
        b.getInflightCreditBalance(),
        b.getInflightDebitBalance());
  }
}
