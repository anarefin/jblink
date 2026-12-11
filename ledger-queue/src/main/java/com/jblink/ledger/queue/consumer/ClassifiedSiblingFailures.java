package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.service.SiblingFailurePolicy;
import org.jspecify.annotations.Nullable;

/**
 * Ticket 15's decision for a failing sibling of a coalesced batch (04 §3.5 step 4): what {@link
 * FailureClassifier} decides on a first try, with the configured insufficient-fund retries. A
 * sibling it would reject is rejected in the batch, with the message its own rejection would store;
 * one it would retry is left QUEUED for its own task, which then goes through {@link
 * RetryRejectPolicy}.
 */
public class ClassifiedSiblingFailures implements SiblingFailurePolicy {

  private final FailureClassifier classifier;
  private final boolean insufficientFundRetries;

  public ClassifiedSiblingFailures(FailureClassifier classifier, boolean insufficientFundRetries) {
    this.classifier = classifier;
    this.insufficientFundRetries = insufficientFundRetries;
  }

  @Override
  public @Nullable Rejection onSiblingFailure(RuntimeException failure) {
    FailureClassifier.Decision decision = classifier.decide(failure, 0, insufficientFundRetries);
    if (decision.action() != FailureClassifier.Action.REJECT) {
      return null;
    }
    return new Rejection(FailureClassifier.rejectionMessage(failure, 0), decision.reason());
  }
}
