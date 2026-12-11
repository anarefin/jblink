package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Ledger;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The {@code data} of {@code ledger.created} and {@code balance.created} (jledger 11, D-111.1): the
 * entity as its creating database transaction wrote it, in the API's snake_case field names.
 * Amounts are exact integers in the balance's minor units; an unset field is left out.
 */
final class EntitySnapshots {

  private EntitySnapshots() {}

  static Map<String, Object> ledger(Ledger l) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("ledger_id", l.ledgerId());
    data.put("name", l.name());
    data.put("created_at", l.createdAt().toString());
    data.put("meta_data", new LinkedHashMap<>(l.metaData()));
    return data;
  }

  static Map<String, Object> balance(Balance b) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("balance_id", b.balanceId());
    data.put("ledger_id", b.ledgerId());
    if (b.indicator() != null) {
      data.put("indicator", b.indicator());
    }
    data.put("currency", b.currency());
    if (b.precision() != null) {
      data.put("precision", b.precision());
    }
    data.put("balance", b.balance());
    data.put("credit_balance", b.creditBalance());
    data.put("debit_balance", b.debitBalance());
    data.put("inflight_balance", b.inflightBalance());
    data.put("inflight_credit_balance", b.inflightCreditBalance());
    data.put("inflight_debit_balance", b.inflightDebitBalance());
    data.put("version", b.version());
    data.put("created_at", b.createdAt().toString());
    data.put("meta_data", new LinkedHashMap<>(b.metaData()));
    return data;
  }
}
