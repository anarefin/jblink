package com.jblink.ledger.app.observability;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * {@code GET /metrics} is an alias of the Actuator Prometheus endpoint (07 §7, 09 §2). The metrics
 * security chain checks the bearer token on {@code /metrics} before the forward.
 */
@Controller
class MetricsAliasController {

  @GetMapping("/metrics")
  String metrics() {
    return "forward:/actuator/prometheus";
  }
}
