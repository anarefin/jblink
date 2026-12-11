package com.jblink.ledger;

import com.jblink.ledger.common.actor.ActorContext;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only endpoints: the request's caller (ADR 0005) as the actor bound in {@link ActorContext}
 * and as the {@code app.actor} a Spring transaction sees, so tests can prove the
 * certificate-to-audit binding end to end; and an echo of a JSON body.
 */
@RestController
class CallerProbeController {

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;

  CallerProbeController(JdbcTemplate jdbc, TransactionTemplate tx) {
    this.jdbc = jdbc;
    this.tx = tx;
  }

  /** Echoes a JSON body as the controller received it (after {@code JBLINK_GENERATED_BY}). */
  @PostMapping("/test-probe/echo")
  Map<String, Object> echo(@RequestBody Map<String, Object> body) {
    return body;
  }

  /**
   * Answers through the servlet container's error page ({@code sendError}, an {@code ERROR}
   * dispatch to {@code /error}) instead of the exception advice. Under {@code /ledgers/} so the
   * scope table lets a reader in.
   */
  @GetMapping("/ledgers/test-probe/send-error")
  void sendError(HttpServletResponse response) throws IOException {
    response.sendError(500);
  }

  @GetMapping("/test-probe/caller")
  Map<String, Object> caller() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("actor", ActorContext.current().orElse(null));
    out.put(
        "db_actor",
        tx.execute(
            s -> jdbc.queryForObject("SELECT current_setting('app.actor', true)", String.class)));
    return out;
  }
}
