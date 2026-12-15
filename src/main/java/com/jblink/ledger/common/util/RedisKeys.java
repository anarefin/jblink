package com.jblink.ledger.common.util;

/**
 * Every Redis key (07 §3), built in one place: {@code ledger:...}. The key strings are part of the
 * deployed state: change one only with a migration note.
 *
 * <p>No key carries a Redis Cluster hash tag: every key, including each shard lock of a hot
 * balance, is taken on its own (never in one multi-key command), so keys may land on any slot.
 */
public final class RedisKeys {

  private static final String ROOT = "ledger:";

  private RedisKeys() {}

  private static String key(String rest) {
    return ROOT + rest;
  }

  // ---------------------------------------------------------------- locks (Redisson)

  /** A balance lock (04 §2, CG-1). */
  public static String balanceLock(String balanceId) {
    return key("lock:balance:" + balanceId);
  }

  /**
   * One shard of a hot balance (jledger 14, D-114): postings to different shards of one balance do
   * not wait on each other.
   */
  public static String balanceShardLock(String balanceId, int shardNo) {
    return balanceLock(balanceId) + ":shard:" + shardNo;
  }

  /** Serializes the refunds of one QUEUED original and its {@code _q} copy (ticket 22). */
  public static String refundLock(String transactionId) {
    return key("lock:refund:" + transactionId);
  }

  /** Serializes the inflight actions on one leg (ticket 20). */
  public static String inflightActionLock(String legId) {
    return key("lock:inflight-action:" + legId);
  }

  /** Serializes an atomic batch's queued items and its rollback (ticket 23). */
  public static String atomicBatchLock(String batchId) {
    return key("lock:atomic-batch:" + batchId);
  }

  // ---------------------------------------------------------------- marks and state

  /** The pending marker of a queued inflight action (IF-7). */
  public static String inflightActionPending(String transactionId) {
    return key("inflight-action:" + transactionId);
  }

  /** The failed mark of an atomic batch (BK-4). */
  public static String atomicBatchFailed(String batchId) {
    return key("atomic-batch:" + batchId);
  }

  /** The mark of an atomic batch whose rollback is complete. */
  public static String atomicBatchRolledBack(String batchId) {
    return key("atomic-batch-rolled-back:" + batchId);
  }

  /** The size and recorded-item count of a tracked queued async atomic batch (BK-6). */
  public static String atomicBatchProgress(String batchId) {
    return key("atomic-batch-progress:" + batchId);
  }

  /** The queued rows of a tracked batch that have not landed yet (BK-6). */
  public static String atomicBatchPending(String batchId) {
    return key("atomic-batch-pending:" + batchId);
  }

  /** The mark of a tracked batch reported as applied or inflight (BK-6). */
  public static String atomicBatchReported(String batchId) {
    return key("atomic-batch-reported:" + batchId);
  }

  /** A hot-lane pair entry (04 §3.5, ticket 19): {@code kind} is the entry kind. */
  public static String hotPair(String kind, String pairKey) {
    return key("hot:" + kind + ":" + pairKey);
  }

  /** The sweeper's claim on one overdue item (04 §5, ticket 17). */
  public static String sweeperClaim(String itemId) {
    return key("sweeper:" + itemId);
  }

  /** The cached monitors of one balance (08 §3, ticket 28). */
  public static String monitors(String balanceId) {
    return key("monitors:" + balanceId);
  }

  /** The lease of the worker processing one reconciliation run (08 §5.4, ticket 36). */
  public static String reconciliationLock(String reconciliationId) {
    return key("lock:reconciliation:" + reconciliationId);
  }

  // ---------------------------------------------------------------- rate limits (07 §6)

  /** The rate-limit bucket of an authenticated principal. */
  public static String rateLimitPrincipal(String principal) {
    return key("ratelimit:principal:" + principal);
  }

  /** The rate-limit bucket of an unauthenticated caller, by address. */
  public static String rateLimitIp(String address) {
    return key("ratelimit:ip:" + address);
  }
}
