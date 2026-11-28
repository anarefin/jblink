package com.jblink.ledger.service;

import com.jblink.ledger.service.model.InflightActionTask;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * A JVM-local {@link InflightActionQueue} for service tests (the Redis adapter is in {@code
 * ledger-queue}): one pending task per task id until {@link #take} hands it to the test.
 */
@Component
public class InProcessInflightActionQueue implements InflightActionQueue {

  private final Map<String, InflightActionTask> pending = new ConcurrentHashMap<>();

  @Override
  public boolean enqueue(InflightActionTask task) {
    return pending.putIfAbsent(task.tenantId() + "/" + task.taskId(), task) == null;
  }

  @Override
  public boolean pending(String tenantId, String transactionId) {
    return pending.containsKey(tenantId + "/" + InflightActionTask.TASK_ID_PREFIX + transactionId);
  }

  /** Removes and returns the pending tasks of {@code tenantId}, as a worker would consume them. */
  public List<InflightActionTask> take(String tenantId) {
    List<InflightActionTask> tasks =
        pending.values().stream().filter(t -> t.tenantId().equals(tenantId)).toList();
    tasks.forEach(t -> pending.remove(t.tenantId() + "/" + t.taskId()));
    return tasks;
  }
}
