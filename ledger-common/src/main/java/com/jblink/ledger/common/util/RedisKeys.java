package com.jblink.ledger.common.util;

/**
 * Every per-tenant Redis key (07 §3, ruling 9), built in one place: {@code ledger:{tenantId}:...}.
 * Each method takes the tenant id first. Keys that are not per tenant (rate limits before a tenant
 * is known) are in {@link Global} and start with {@code ledger:} only. The key strings are part of
 * the deployed state: change one only with a migration note.
 */
public final class RedisKeys {

  private static final String ROOT = "ledger:";

  private RedisKeys() {}

  private static String tenant(String tenantId, String rest) {
    return ROOT + tenantId + ":" + rest;
  }

  // ---------------------------------------------------------------- locks (Redisson)

  /** A balance lock (04 §2, CG-1). */
  public static String balanceLock(String tenantId, String balanceId) {
    return tenant(tenantId, "lock:balance:" + balanceId);
  }

  /**
   * One shard of a hot balance (jledger 14, D-114): postings to different shards of one balance do
   * not wait on each other.
   */
  public static String balanceShardLock(String tenantId, String balanceId, int shardNo) {
    return balanceLock(tenantId, balanceId) + ":shard:" + shardNo;
  }

  /** Serializes the refunds of one QUEUED original and its {@code _q} copy (ticket 22). */
  public static String refundLock(String tenantId, String transactionId) {
    return tenant(tenantId, "lock:refund:" + transactionId);
  }

  /** Serializes the inflight actions on one leg (ticket 20). */
  public static String inflightActionLock(String tenantId, String legId) {
    return tenant(tenantId, "lock:inflight-action:" + legId);
  }

  /** Serializes an atomic batch's queued items and its rollback (ticket 23). */
  public static String atomicBatchLock(String tenantId, String batchId) {
    return tenant(tenantId, "lock:atomic-batch:" + batchId);
  }

  /**
   * Serializes the lineage work on one identity's shadow and aggregate balances (ticket 37; Jblink
   * {@code acquireLineageLocks}).
   */
  public static String lineageLock(String tenantId, String identityId) {
    return tenant(tenantId, "lock:lineage:" + identityId);
  }

  // ---------------------------------------------------------------- marks and state

  /** The pending marker of a queued inflight action (IF-7). */
  public static String inflightActionPending(String tenantId, String transactionId) {
    return tenant(tenantId, "inflight-action:" + transactionId);
  }

  /** The failed mark of an atomic batch (BK-4). */
  public static String atomicBatchFailed(String tenantId, String batchId) {
    return tenant(tenantId, "atomic-batch:" + batchId);
  }

  /** The mark of an atomic batch whose rollback is complete. */
  public static String atomicBatchRolledBack(String tenantId, String batchId) {
    return tenant(tenantId, "atomic-batch-rolled-back:" + batchId);
  }

  /** The size and recorded-item count of a tracked queued async atomic batch (BK-6). */
  public static String atomicBatchProgress(String tenantId, String batchId) {
    return tenant(tenantId, "atomic-batch-progress:" + batchId);
  }

  /** The queued rows of a tracked batch that have not landed yet (BK-6). */
  public static String atomicBatchPending(String tenantId, String batchId) {
    return tenant(tenantId, "atomic-batch-pending:" + batchId);
  }

  /** The mark of a tracked batch reported as applied or inflight (BK-6). */
  public static String atomicBatchReported(String tenantId, String batchId) {
    return tenant(tenantId, "atomic-batch-reported:" + batchId);
  }

  /** A hot-lane pair entry (04 §3.5, ticket 19): {@code kind} is the entry kind. */
  public static String hotPair(String tenantId, String kind, String pairKey) {
    return tenant(tenantId, "hot:" + kind + ":" + pairKey);
  }

  /** The sweeper's claim on one overdue item (04 §5, ticket 17). */
  public static String sweeperClaim(String tenantId, String itemId) {
    return tenant(tenantId, "sweeper:" + itemId);
  }

  /** A tenant caller's rate-limit bucket (07 §6). */
  public static String rateLimit(String tenantId, String principal) {
    return tenant(tenantId, "ratelimit:" + principal);
  }

  /** The tenant's API-key suspension marker (ticket 04). */
  public static String apiKeysSuspended(String tenantId) {
    return tenant(tenantId, "apikeys-suspended");
  }

  /**
   * Marks a queued search-index refresh of one document (08 §4, ticket 33), so metadata updates in
   * a row enqueue it once; the indexer clears it before re-reading the row.
   */
  public static String searchIndexRefresh(String tenantId, String collection, String documentId) {
    return tenant(tenantId, "index:refresh:" + collection + ":" + documentId);
  }

  /** The cached monitors of one balance (08 §3, ticket 28; spec {@code monitors:{t}:{b}}). */
  public static String monitors(String tenantId, String balanceId) {
    return tenant(tenantId, "monitors:" + balanceId);
  }

  /** The cached active hooks of one type (ticket 27, 08 §2); {@code type} is the hook type. */
  public static String activeHooks(String tenantId, String type) {
    return tenant(tenantId, "hooks:active:" + type);
  }

  /** The progress of the tenant's latest search reindex (08 §4, ticket 34). */
  public static String reindexProgress(String tenantId) {
    return tenant(tenantId, "reindex:progress");
  }

  /** Held while a search reindex of the tenant runs (ticket 34). */
  public static String reindexRunning(String tenantId) {
    return tenant(tenantId, "reindex:running");
  }

  /** The lease of the worker processing one reconciliation run (08 §5.4, ticket 36). */
  public static String reconciliationLock(String tenantId, String reconciliationId) {
    return tenant(tenantId, "lock:reconciliation:" + reconciliationId);
  }

  /** Keys that are not per tenant (ruling 9): {@code ledger:} without a tenant. */
  public static final class Global {

    private Global() {}

    /** The rate-limit bucket of a principal with no tenant (a platform caller). */
    public static String rateLimitPrincipal(String principal) {
      return ROOT + "ratelimit:principal:" + principal;
    }

    /** The rate-limit bucket of an unauthenticated caller, by address. */
    public static String rateLimitIp(String address) {
      return ROOT + "ratelimit:ip:" + address;
    }

    /** The progress of the platform admin's latest all-tenants search reindex (ticket 34). */
    public static String reindexAllProgress() {
      return ROOT + "reindex:all:progress";
    }

    /** Held while an all-tenants search reindex runs (ticket 34). */
    public static String reindexAllRunning() {
      return ROOT + "reindex:all:running";
    }

    // ------------------------------------------------ queues of tickets 26-40 (entries name their
    // tenant, ruling 9)

    /** The webhook delivery stream ({@code JBLINK_QUEUE_WEBHOOK}; ticket 26). */
    public static String webhookStream() {
      return ROOT + "q:webhook";
    }

    /** The backoff ZSET of failed webhook deliveries waiting for their next attempt. */
    public static String webhookDelayed() {
      return ROOT + "q:webhook-delayed";
    }

    /** Webhook deliveries that failed their last attempt. */
    public static String webhookDeadLetters() {
      return ROOT + "q:webhook:dlq";
    }

    /** The hook call stream; pre- and post-transaction calls share it (ticket 27). */
    public static String hookStream() {
      return ROOT + "q:hook";
    }

    /** The backoff ZSET of failed hook calls waiting for their next attempt. */
    public static String hookDelayed() {
      return ROOT + "q:hook-delayed";
    }

    /** The search indexing stream (ticket 33). */
    public static String indexStream() {
      return ROOT + "q:index";
    }

    /** Held by the instance creating or patching the Typesense collections (ticket 33). */
    public static String searchSchemaLock() {
      return ROOT + "lock:job:search-schema";
    }
  }
}
