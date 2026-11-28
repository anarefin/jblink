package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.filter.FilterCondition;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The general-ledger id translation of 02 §2.2 and ID-3: clients only ever see {@value #PUBLIC_ID};
 * the row is stored as {@code general_ledger_id:<tenant_id>} because {@code ledger_id} is globally
 * unique. Applied at the service boundary in both directions.
 */
public final class GeneralLedgerIds {

  /** The id clients send and see. */
  public static final String PUBLIC_ID = "general_ledger_id";

  /** The stored form's prefix; the tenant id follows. */
  public static final String STORED_PREFIX = PUBLIC_ID + ":";

  private GeneralLedgerIds() {}

  /** The stored id for a client-supplied ledger id in {@code tenantId}. */
  public static String toStored(String ledgerId, String tenantId) {
    return PUBLIC_ID.equals(ledgerId) ? STORED_PREFIX + tenantId : ledgerId;
  }

  /** The id a client sees for a stored ledger id. */
  public static String toPublic(String storedId) {
    return storedId.startsWith(STORED_PREFIX) ? PUBLIC_ID : storedId;
  }

  /**
   * Rewrites {@value #PUBLIC_ID} operands of a filter on {@code field} (such as {@code ledger_id})
   * into the tenant's stored id; other filters are returned unchanged.
   */
  public static FilterCondition toStored(FilterCondition filter, String field, String tenantId) {
    if (!filter.field().equals(field)) {
      return filter;
    }
    List<@Nullable Object> values = new ArrayList<>();
    for (Object value : filter.values()) {
      values.add(translate(value, tenantId));
    }
    return filter.withOperands(translate(filter.value(), tenantId), values);
  }

  private static @Nullable Object translate(@Nullable Object value, String tenantId) {
    return value instanceof String s ? toStored(s, tenantId) : value;
  }
}
