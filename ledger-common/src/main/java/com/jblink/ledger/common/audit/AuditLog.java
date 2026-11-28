package com.jblink.ledger.common.audit;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * The structured application audit log (07 §11): auth failures, tenant admin actions and, in later
 * tickets, key, hook, detokenize and backup events. One line per event on the {@code ledger.audit}
 * logger, as {@code audit event=<name> k=v ...}, with the same pairs attached as SLF4J key-values
 * for structured encoders.
 *
 * <p>Callers pass identifiers only (tenant id, path, reason code). Never pass master keys, API
 * keys, webhook secrets or request bodies.
 */
public final class AuditLog {

  private static final Logger log = LoggerFactory.getLogger("ledger.audit");
  private static final Pattern UNSAFE = Pattern.compile("[\\s\"=]");

  private final String event;
  private final Map<String, String> fields = new LinkedHashMap<>();

  private AuditLog(String event) {
    this.event = event;
  }

  public static AuditLog event(String event) {
    return new AuditLog(event);
  }

  /** Adds a field; {@code null} values are skipped, unsafe characters replaced. */
  public AuditLog with(String key, @Nullable Object value) {
    if (value != null) {
      fields.put(key, UNSAFE.matcher(String.valueOf(value)).replaceAll("_"));
    }
    return this;
  }

  public void info() {
    emit(log.atInfo());
  }

  public void warn() {
    emit(log.atWarn());
  }

  /**
   * A field already in the MDC (such as the request's {@code tenant_id}) stays in the message but
   * is not attached again as a key-value: structured encoders refuse duplicate keys and would drop
   * the whole event.
   */
  private void emit(LoggingEventBuilder builder) {
    StringBuilder line = new StringBuilder("audit event=").append(event);
    builder = builder.addKeyValue("event", event);
    for (Map.Entry<String, String> field : fields.entrySet()) {
      line.append(' ').append(field.getKey()).append('=').append(field.getValue());
      if (MDC.get(field.getKey()) == null) {
        builder = builder.addKeyValue(field.getKey(), field.getValue());
      }
    }
    builder.log(line.toString());
  }
}
