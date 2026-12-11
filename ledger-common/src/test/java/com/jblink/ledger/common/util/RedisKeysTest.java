package com.jblink.ledger.common.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 07 §3: every Redis key starts with {@code ledger:}. */
class RedisKeysTest {

  @Test
  void everyKeyStartsWithTheLedgerPrefix() throws Exception {
    List<Method> keys =
        Arrays.stream(RedisKeys.class.getDeclaredMethods())
            .filter(m -> Modifier.isPublic(m.getModifiers()) && Modifier.isStatic(m.getModifiers()))
            .toList();
    assertThat(keys).hasSizeGreaterThanOrEqualTo(16);
    for (Method m : keys) {
      assertThat(m.getReturnType()).isEqualTo(String.class);
      Class<?>[] types = m.getParameterTypes();
      Object[] args = new Object[types.length];
      for (int i = 0; i < types.length; i++) {
        args[i] = types[i] == int.class ? (Object) 1 : "x";
      }
      String key = (String) m.invoke(null, args);
      assertThat(key).as(m.getName()).startsWith("ledger:").doesNotContain("{", "}");
    }
  }

  // The key strings are deployed state: pinned, so a refactor cannot move them by accident.
  @Test
  void theKeyStringsArePinned() {
    assertThat(RedisKeys.balanceLock("b")).isEqualTo("ledger:lock:balance:b");
    assertThat(RedisKeys.balanceShardLock("b", 3)).isEqualTo("ledger:lock:balance:b:shard:3");
    assertThat(RedisKeys.refundLock("x")).isEqualTo("ledger:lock:refund:x");
    assertThat(RedisKeys.inflightActionLock("x")).isEqualTo("ledger:lock:inflight-action:x");
    assertThat(RedisKeys.atomicBatchLock("b")).isEqualTo("ledger:lock:atomic-batch:b");
    assertThat(RedisKeys.inflightActionPending("x")).isEqualTo("ledger:inflight-action:x");
    assertThat(RedisKeys.atomicBatchFailed("b")).isEqualTo("ledger:atomic-batch:b");
    assertThat(RedisKeys.atomicBatchRolledBack("b")).isEqualTo("ledger:atomic-batch-rolled-back:b");
    assertThat(RedisKeys.atomicBatchProgress("b")).isEqualTo("ledger:atomic-batch-progress:b");
    assertThat(RedisKeys.atomicBatchPending("b")).isEqualTo("ledger:atomic-batch-pending:b");
    assertThat(RedisKeys.atomicBatchReported("b")).isEqualTo("ledger:atomic-batch-reported:b");
    assertThat(RedisKeys.hotPair("state", "p")).isEqualTo("ledger:hot:state:p");
    assertThat(RedisKeys.sweeperClaim("i")).isEqualTo("ledger:sweeper:i");
    assertThat(RedisKeys.monitors("b")).isEqualTo("ledger:monitors:b");
    assertThat(RedisKeys.reconciliationLock("r")).isEqualTo("ledger:lock:reconciliation:r");
    assertThat(RedisKeys.rateLimitPrincipal("p")).isEqualTo("ledger:ratelimit:principal:p");
    assertThat(RedisKeys.rateLimitIp("10.0.0.1")).isEqualTo("ledger:ratelimit:ip:10.0.0.1");
  }
}
