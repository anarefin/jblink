package com.jblink.ledger.app.observability;

import com.jblink.ledger.queue.consumer.QueueInspector;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.stereotype.Component;

/**
 * {@code GET /actuator/queues} (09 §2), Blnk's asynqmon replacement: per partition stream, the
 * depth (entries not yet acknowledged), how many are delivered and pending, and the instance that
 * holds the partition lease. Guarded like {@code /metrics}, by the metrics bearer token. Retry and
 * dead-letter counts join with ticket 15.
 */
@Component
@Endpoint(id = "queues")
public class QueuesEndpoint {

  private final QueueInspector inspector;

  public QueuesEndpoint(QueueInspector inspector) {
    this.inspector = inspector;
  }

  @ReadOperation
  public Map<String, Object> queues() {
    List<Map<String, @Nullable Object>> partitions =
        inspector.partitions().stream()
            .map(p -> {
              Map<String, @Nullable Object> row = new LinkedHashMap<>();
              row.put("partition", p.partition());
              row.put("stream", p.stream());
              row.put("depth", p.depth());
              row.put("pending", p.pending());
              row.put("lease_owner", p.leaseOwner());
              return row;
            })
            .toList();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("number_of_queues", inspector.numberOfQueues());
    body.put("partitions", partitions);
    return body;
  }
}
