package com.jblink.ledger;

import com.jblink.ledger.common.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only tenant endpoint: reports the request's bound tenant and the {@code app.tenant_id} a
 * Spring transaction sees, so tests can prove the request-to-RLS binding end to end.
 */
@RestController
class TenantProbeController {

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;

  TenantProbeController(JdbcTemplate jdbc, TransactionTemplate tx) {
    this.jdbc = jdbc;
    this.tx = tx;
  }

  /** Echoes a JSON body as the controller received it (after {@code JBLINK_GENERATED_BY}). */
  @org.springframework.web.bind.annotation.PostMapping("/test-probe/echo")
  Map<String, Object> echo(
      @org.springframework.web.bind.annotation.RequestBody Map<String, Object> body) {
    return body;
  }

  @GetMapping("/test-probe/tenant")
  Map<String, Object> tenant() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("context", TenantContext.current().orElse(null));
    out.put(
        "db_setting",
        tx.execute(s ->
            jdbc.queryForObject("SELECT current_setting('app.tenant_id', true)", String.class)));
    out.put(
        "general_ledgers",
        tx.execute(s ->
            jdbc.queryForList(
                "SELECT ledger_id FROM ledgers WHERE ledger_id LIKE 'general_ledger_id:%'",
                String.class)));
    return out;
  }
}
