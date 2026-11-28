package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.service.domain.Lineage;
import com.jblink.ledger.service.outbox.OutboxEventType;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Fund lineage events (tickets 37, 38; 08 §6, D-2). */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class LineageEvents {

  /**
   * Lineage events are not ordered by the relay: the processor itself waits for a balance's earlier
   * unfinished lineage events (08 §6).
   */
  static final String LINEAGE_AGGREGATE = "lineage";

  private final OutboxWrites writes;

  LineageEvents(OutboxWrites writes) {
    this.writes = writes;
  }

  /**
   * The {@code LINEAGE} event of an applied row whose source is tracked, or whose destination is
   * tracked and which names a {@code JBLINK_LINEAGE_PROVIDER}; nothing otherwise. Deduplicated by
   * {@code transaction_id}.
   *
   * @return the outbox id, or {@code null} when no event was needed
   */
  @Nullable Long lineage(PreparedTransaction row, BalanceEntity source, BalanceEntity destination) {
    String provider = Lineage.provider(row.metaData());
    Lineage.Type type =
        Lineage.typeOf(provider, source.isTrackFundLineage(), destination.isTrackFundLineage());
    if (type == null) {
      return null;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("transaction_id", row.transactionId());
    payload.put("lineage_type", type.wire());
    payload.put("source_balance_id", source.getBalanceId());
    payload.put("destination_balance_id", destination.getBalanceId());
    payload.put("provider", provider == null ? "" : provider);
    payload.put("inflight", row.inflight());
    return writes.publish(
        writes.insert(
            OutboxEventType.LINEAGE,
            LINEAGE_AGGREGATE,
            row.transactionId(),
            row.transactionId(),
            payload));
  }

  /**
   * Ticket 38: the {@code shadow_commit} or {@code shadow_void} {@code LINEAGE} event of a commit
   * or void {@code child} of the inflight {@code leg}, when the leg has lineage (its shadows follow
   * it); nothing otherwise. The dedup key is the work id {@code <leg>_<child>_<type>}, so each
   * commit is followed once. The aggregate is the leg, as for its own lineage event, so the relay
   * never delivers the follow-up before the event that posts the shadows.
   *
   * @param amount the part of the leg this child settled, in minor units
   * @param settlesRest whether nothing of the leg stays inflight after it
   * @return the outbox id, or {@code null} when no event was needed
   */
  @Nullable Long shadowWork(
      PreparedTransaction leg,
      PreparedTransaction child,
      boolean commit,
      BigInteger amount,
      boolean settlesRest,
      BalanceEntity source,
      BalanceEntity destination) {
    if (!Lineage.needsShadowWork(
        leg.metaData(), source.isTrackFundLineage(), destination.isTrackFundLineage())) {
      return null;
    }
    String type = commit ? Lineage.SHADOW_COMMIT : Lineage.SHADOW_VOID;
    String provider = Lineage.provider(leg.metaData());
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("transaction_id", leg.transactionId());
    payload.put("lineage_type", type);
    payload.put("commit_id", child.transactionId());
    payload.put("precise_amount", amount);
    payload.put("final", settlesRest);
    payload.put("source_balance_id", source.getBalanceId());
    payload.put("destination_balance_id", destination.getBalanceId());
    payload.put("provider", provider == null ? "" : provider);
    payload.put("inflight", false);
    return writes.publish(
        writes.insert(
            OutboxEventType.LINEAGE,
            LINEAGE_AGGREGATE,
            leg.transactionId(),
            Lineage.shadowWorkId(leg.transactionId(), child.transactionId(), type),
            payload));
  }
}
