package com.jblink.ledger.app.observability;

import com.jblink.ledger.common.util.GoDurations;
import com.jblink.ledger.queue.consumer.QueueInspector;
import com.jblink.ledger.service.RecoveryRunLog;
import com.jblink.ledger.service.model.RecoveryRun;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.stereotype.Component;

/**
 * {@code GET /actuator/queues} (09 §2), Jblink's asynqmon replacement: per partition stream, the
 * depth (entries not yet acknowledged), how many are delivered and pending, and the instance that
 * holds the partition lease, plus (ticket 15) the due retries on its retry stream and the messages
 * it dead-lettered; overall, the retries still backing off, the size of the dead-letter stream and
 * (ticket 17) the last recovery run. Guarded like {@code /metrics}, by the metrics bearer token.
 */
@Component
@Endpoint(id = "queues")
public class QueuesEndpoint {

  private final QueueInspector inspector;
  private final RecoveryRunLog recoveryRuns;

  public QueuesEndpoint(QueueInspector inspector, RecoveryRunLog recoveryRuns) {
    this.inspector = inspector;
    this.recoveryRuns = recoveryRuns;
  }

  @ReadOperation
  public Map<String, @Nullable Object> queues() {
    List<Map<String, @Nullable Object>> partitions =
        inspector.partitions().stream()
            .map(p -> {
              Map<String, @Nullable Object> row = new LinkedHashMap<>();
              row.put("partition", p.partition());
              row.put("stream", p.stream());
              row.put("depth", p.depth());
              row.put("pending", p.pending());
              row.put("lease_owner", p.leaseOwner());
              row.put("retry", p.retrying());
              row.put("dead_lettered", p.deadLettered());
              return row;
            })
            .toList();
    Map<String, @Nullable Object> body = new LinkedHashMap<>();
    body.put("number_of_queues", inspector.numberOfQueues());
    body.put("partitions", partitions);
    body.put("retry_backing_off", inspector.retriesBackingOff());
    body.put("dlq", inspector.deadLetters());
    body.put("last_recovery", recoveryRuns.last().map(QueuesEndpoint::recovery).orElse(null));
    return body;
  }

  /** Ticket 17: the last stuck-transaction recovery run (04 §6), on any instance. */
  private static Map<String, @Nullable Object> recovery(RecoveryRun run) {
    Map<String, @Nullable Object> row = new LinkedHashMap<>();
    row.put("trigger", run.trigger());
    row.put("tenant_id", run.tenantId());
    row.put("threshold", GoDurations.format(run.threshold()));
    row.put("started_at", run.startedAt().toString());
    row.put("finished_at", run.finishedAt().toString());
    row.put("examined", run.examined());
    row.put("recovered", run.recovered());
    row.put("rejected", run.rejected());
    row.put("failed", run.failed());
    return row;
  }
}
