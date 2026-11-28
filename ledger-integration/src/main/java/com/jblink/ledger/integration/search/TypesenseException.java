package com.jblink.ledger.integration.search;

import java.util.Locale;

/**
 * A Typesense request that failed: an HTTP error answer, or no answer at all ({@link
 * #isTransport()}). Port of Jblink {@code internal/search/errors.go}: an answer at Typesense's
 * memory limit ({@code OUT_OF_MEMORY}) or a 503 is {@linkplain #isBackpressure() backpressure},
 * which the indexer retries without counting an attempt (08 §4). The message never holds a key.
 */
public class TypesenseException extends RuntimeException {

  private static final long serialVersionUID = 1L;
  static final String OUT_OF_MEMORY = "OUT_OF_MEMORY";
  static final int TRANSPORT = 0;
  private static final int MAX_BODY = 300;

  private final int status;
  private final String body;

  public TypesenseException(int status, String body) {
    super("typesense answered " + status + ": " + bounded(body));
    this.status = status;
    this.body = body;
  }

  private TypesenseException(Throwable cause) {
    super("typesense unreachable: " + cause.getClass().getSimpleName(), cause);
    this.status = TRANSPORT;
    this.body = "";
  }

  static TypesenseException transport(Throwable cause) {
    return new TypesenseException(cause);
  }

  /** The HTTP status, or 0 when Typesense did not answer. */
  public int status() {
    return status;
  }

  public String body() {
    return body;
  }

  public boolean isTransport() {
    return status == TRANSPORT;
  }

  /** Typesense is at its memory limit or unavailable (08 §4). */
  public boolean isBackpressure() {
    return status == 503 || isOutOfMemory(body);
  }

  static boolean isOutOfMemory(String text) {
    return text.toUpperCase(Locale.ROOT).contains(OUT_OF_MEMORY);
  }

  private static String bounded(String body) {
    return body.length() <= MAX_BODY ? body : body.substring(0, MAX_BODY);
  }
}
