package com.jblink.ledger.queue.consumer;

import java.util.Map;
import org.redisson.api.stream.StreamMessageId;

/**
 * One entry of a partition stream as a consumer received it.
 *
 * @param partition the 1-based partition
 * @param redelivered taken over with {@code XAUTOCLAIM} rather than read new
 */
public record PartitionMessage(
    int partition, StreamMessageId id, Map<String, String> fields, boolean redelivered) {

  public PartitionMessage {
    fields = Map.copyOf(fields);
  }
}
