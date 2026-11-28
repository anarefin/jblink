package com.jblink.ledger.service;

import com.jblink.ledger.service.model.RecoveryRun;
import java.util.Optional;

/**
 * Where the last recovery run is kept for {@code /actuator/queues} (09 §2); the queue module keeps
 * it in Redis so every instance shows it.
 */
public interface RecoveryRunLog {

  void record(RecoveryRun run);

  Optional<RecoveryRun> last();
}
