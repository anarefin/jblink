package com.jblink.ledger.common.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Ruling 9 (07 §3): every per-tenant Redis key starts with {@code ledger:{tenantId}:}. */
class RedisKeysTest {

  @Test
  void everyPerTenantKeyStartsWithTheTenantPrefix() throws Exception {
    List<Method> keys =
        Arrays.stream(RedisKeys.class.getDeclaredMethods())
            .filter(m -> Modifier.isPublic(m.getModifiers()) && Modifier.isStatic(m.getModifiers()))
            .toList();
    assertThat(keys).hasSizeGreaterThanOrEqualTo(14);
    for (Method m : keys) {
      assertThat(m.getReturnType()).isEqualTo(String.class);
      Object[] args = new Object[m.getParameterCount()];
      Arrays.fill(args, "x");
      args[0] = "tnt_1";
      assertThat((String) m.invoke(null, args)).as(m.getName()).startsWith("ledger:tnt_1:");
    }
  }

  @Test
  void globalKeysHaveNoTenant() {
    assertThat(RedisKeys.Global.rateLimitIp("10.0.0.1")).isEqualTo("ledger:ratelimit:ip:10.0.0.1");
    assertThat(RedisKeys.Global.rateLimitPrincipal("p")).isEqualTo("ledger:ratelimit:principal:p");
    // The 26-40 queue keys moved here unchanged (they are deployed state).
    assertThat(RedisKeys.Global.webhookStream()).isEqualTo("ledger:q:webhook");
    assertThat(RedisKeys.Global.webhookDelayed()).isEqualTo("ledger:q:webhook-delayed");
    assertThat(RedisKeys.Global.webhookDeadLetters()).isEqualTo("ledger:q:webhook:dlq");
    assertThat(RedisKeys.Global.hookStream()).isEqualTo("ledger:q:hook");
    assertThat(RedisKeys.Global.hookDelayed()).isEqualTo("ledger:q:hook-delayed");
    assertThat(RedisKeys.Global.indexStream()).isEqualTo("ledger:q:index");
    assertThat(RedisKeys.Global.searchSchemaLock()).isEqualTo("ledger:lock:job:search-schema");
  }

  // The key strings are deployed state: pinned, so a refactor cannot move them by accident.
  @Test
  void theKeyStringsAreUnchanged() {
    assertThat(RedisKeys.balanceLock("t", "b")).isEqualTo("ledger:t:lock:balance:b");
    assertThat(RedisKeys.refundLock("t", "x")).isEqualTo("ledger:t:lock:refund:x");
    assertThat(RedisKeys.inflightActionLock("t", "x")).isEqualTo("ledger:t:lock:inflight-action:x");
    assertThat(RedisKeys.atomicBatchLock("t", "b")).isEqualTo("ledger:t:lock:atomic-batch:b");
    assertThat(RedisKeys.inflightActionPending("t", "x")).isEqualTo("ledger:t:inflight-action:x");
    assertThat(RedisKeys.atomicBatchFailed("t", "b")).isEqualTo("ledger:t:atomic-batch:b");
    assertThat(RedisKeys.atomicBatchRolledBack("t", "b"))
        .isEqualTo("ledger:t:atomic-batch-rolled-back:b");
    assertThat(RedisKeys.hotPair("t", "state", "p")).isEqualTo("ledger:t:hot:state:p");
    assertThat(RedisKeys.sweeperClaim("t", "i")).isEqualTo("ledger:t:sweeper:i");
    assertThat(RedisKeys.rateLimit("t", "p")).isEqualTo("ledger:t:ratelimit:p");
    assertThat(RedisKeys.apiKeysSuspended("t")).isEqualTo("ledger:t:apikeys-suspended");
    assertThat(RedisKeys.activeHooks("t", "PRE_TRANSACTION"))
        .isEqualTo("ledger:t:hooks:active:PRE_TRANSACTION");
  }
}
