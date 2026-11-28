package com.jblink.ledger.queue.hook;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.HookQueue;
import com.jblink.ledger.service.model.HookCall;
import java.util.LinkedHashMap;
import java.util.Map;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.client.codec.StringCodec;

/** {@link HookQueue} on {@code ledger:q:hook}: one XADD per call, attempt 1. */
public class RedisHookQueue implements HookQueue {

  private final RedissonClient redisson;

  public RedisHookQueue(RedissonClient redisson) {
    this.redisson = redisson;
  }

  @Override
  public void enqueue(HookCall call) {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put(HookStream.TENANT_ID, call.tenantId());
    fields.put(HookStream.HOOK_ID, call.hookId());
    fields.put(HookStream.HOOK_TYPE, call.type().name());
    fields.put(HookStream.TRANSACTION_ID, call.transactionId());
    fields.put(HookStream.ATTEMPT, "1");
    fields.put(HookStream.BODY, call.body());
    redisson
        .<String, String>getStream(RedisKeys.Global.hookStream(), StringCodec.INSTANCE)
        .add(StreamAddArgs.entries(fields));
  }
}
