package com.jblink.ledger.persistence.specification;

/** How a whitelisted column's operands are typed before they are bound. */
public enum ColumnType {
  /** Operands are bound as text; the only type {@code like}/{@code ilike} apply to. */
  TEXT,
  /** Operands must be numbers and are bound as {@link java.math.BigDecimal}. */
  NUMERIC,
  /** Operands must be dates or timestamps and are bound as {@link java.time.Instant} (UTC). */
  TIMESTAMP,
  /** A JSONB document: filtered by {@code <field>.<key>} paths, itself only by null checks. */
  JSONB
}
