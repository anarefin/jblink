package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.model.BalanceMonitor;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The {@code balance.monitor} webhook's {@code data} (08 §1, §3): the monitor in Jblink's field
 * order ({@code model.BalanceMonitor}, never {@code call_back_url}) plus, under {@code balance},
 * the snapshot that fired it. Amounts are JSON numbers (API-4).
 */
final class BalanceMonitorJson {

  private BalanceMonitorJson() {}

  static Map<String, Object> webhookData(BalanceMonitor monitor, BalanceSnapshot balance) {
    Map<String, Object> data = monitor(monitor);
    Map<String, Object> snapshot = new LinkedHashMap<>();
    snapshot.put("balance_id", balance.balanceId());
    snapshot.put("balance", balance.balance());
    snapshot.put("credit_balance", balance.creditBalance());
    snapshot.put("debit_balance", balance.debitBalance());
    snapshot.put("inflight_balance", balance.inflightBalance());
    snapshot.put("inflight_credit_balance", balance.inflightCreditBalance());
    snapshot.put("inflight_debit_balance", balance.inflightDebitBalance());
    snapshot.put("version", balance.version());
    data.put("balance", snapshot);
    return data;
  }

  static Map<String, Object> monitor(BalanceMonitor m) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("monitor_id", m.monitorId());
    data.put("balance_id", m.balanceId());
    String description = m.description();
    if (description != null && !description.isEmpty()) {
      data.put("description", description);
    }
    data.put("created_at", m.createdAt().toString());
    Map<String, Object> condition = new LinkedHashMap<>();
    condition.put("value", plain(m.condition().value()));
    condition.put("precision", m.condition().precision());
    condition.put("precise_value", m.condition().preciseValue());
    condition.put("field", m.condition().field());
    condition.put("operator", m.condition().operator());
    data.put("condition", condition);
    data.put("trigger", m.trigger());
    Boolean state = m.conditionState();
    if (state != null) {
      data.put("condition_state", state);
    }
    return data;
  }

  /** Go prints the float64 threshold in its shortest form: {@code 1000}, not {@code 1000.00}. */
  static BigDecimal plain(BigDecimal value) {
    return new BigDecimal(value.stripTrailingZeros().toPlainString());
  }
}
