package com.jblink.ledger.service;

import com.jblink.ledger.service.model.InflightActionTask;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestComponent;

/**
 * A JVM-local {@link InflightActionQueue} for service tests (the Redis adapter is in the {@code
 * queue} package): one pending task per task id until {@link #take} hands it to the test. Tests
 * that read it {@link #clear} it first, since the Spring context (and this bean) is shared.
 */
@TestComponent
public class InProcessInflightActionQueue implements InflightActionQueue {

  private final Map<String, InflightActionTask> pending = new ConcurrentHashMap<>();

  @Override
  public boolean enqueue(InflightActionTask task) {
    return pending.putIfAbsent(task.taskId(), task) == null;
  }

  @Override
  public boolean pending(String transactionId) {
    return pending.containsKey(InflightActionTask.TASK_ID_PREFIX + transactionId);
  }

  /** Removes and returns every pending task, as a worker would consume them. */
  public List<InflightActionTask> take() {
    List<InflightActionTask> tasks = new ArrayList<>(pending.values());
    tasks.forEach(t -> pending.remove(t.taskId()));
    return tasks;
  }

  /** Drops every pending task. */
  public void clear() {
    pending.clear();
  }
}
