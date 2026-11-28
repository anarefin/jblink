package com.jblink.ledger.integration.net;

import java.net.URI;

/**
 * A failed send to a tenant-set URL (item 8). Its message names only the URL's origin and the kind
 * of failure, and it carries no cause, so a secret token in the path or query never reaches a log
 * line, a span or a stored failure reason.
 */
public final class OutboundSendException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String kind;

  public OutboundSendException(URI target, Throwable failure) {
    super(
        "POST to " + OutboundUrlGuard.origin(target) + " failed: " + kind(failure),
        null,
        false,
        false);
    this.kind = kind(failure);
  }

  /** The failure's kind (an exception class name), never its message. */
  public String kind() {
    return kind;
  }

  private static String kind(Throwable failure) {
    Throwable root = failure;
    for (int i = 0; i < 16 && root.getCause() != null; i++) {
      root = root.getCause();
    }
    return root.getClass().getSimpleName();
  }
}
