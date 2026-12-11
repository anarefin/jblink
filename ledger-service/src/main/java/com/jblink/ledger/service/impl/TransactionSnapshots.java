package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.util.Money;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The {@code data} of a transaction event (jledger 10, D-110.1): the row exactly as it is written
 * in the event's own database transaction, in the API's snake_case field names. It is stored with
 * the event, so a later metadata update never changes it. Amounts are exact ({@code amount} a
 * decimal, {@code precise_amount} an integer); an unset date is left out, as in responses (D-23).
 */
final class TransactionSnapshots {

  private TransactionSnapshots() {}

  static Map<String, Object> of(PreparedTransaction t) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("transaction_id", t.transactionId());
    putIfSet(data, "parent_transaction", t.parentTransaction());
    data.put("amount", Money.amount(t.preciseAmount(), t.precision()));
    data.put("precise_amount", t.preciseAmount());
    data.put("precision", t.precision());
    data.put("currency", t.currency());
    data.put("source", t.source());
    data.put("destination", t.destination());
    data.put("reference", t.reference());
    data.put("description", t.description());
    data.put("status", t.status().name());
    data.put("hash", t.hash());
    data.put("allow_overdraft", t.allowOverdraft());
    data.put("overdraft_limit", t.overdraftLimit());
    data.put("inflight", t.inflight());
    data.put("atomic", t.atomic());
    putIfSet(data, "created_at", t.createdAt());
    putIfSet(data, "effective_date", t.effectiveDate());
    putIfSet(data, "scheduled_for", t.scheduledFor());
    putIfSet(data, "inflight_expiry_date", t.inflightExpiryDate());
    putIfSet(data, "inflight_commit_date", t.inflightCommitDate());
    data.put("meta_data", new LinkedHashMap<>(t.metaData()));
    return data;
  }

  private static void putIfSet(Map<String, Object> data, String key, @Nullable Object value) {
    if (value != null) {
      data.put(key, value instanceof Instant i ? i.toString() : value);
    }
  }
}
