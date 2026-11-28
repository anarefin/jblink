package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.service.model.TransactionTask;

/**
 * Told each time a queued task fails because its balance locks were contended (04 §3.4). The hook
 * for the hot-pair contention counter of ticket 19 (04 §3.6); the default does nothing. Called on
 * the partition consumer's thread, so it must be quick and must not throw.
 */
@FunctionalInterface
public interface LockContentionListener {

  LockContentionListener NONE = task -> {};

  void onLockContention(TransactionTask task);
}
