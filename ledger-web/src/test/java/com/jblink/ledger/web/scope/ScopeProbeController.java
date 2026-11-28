package com.jblink.ledger.web.scope;

import com.jblink.ledger.common.tenant.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only catch-all endpoint: any path and method that passes the security chain answers 200,
 * echoing the (possibly rewritten) body and the bound tenant.
 */
@RestController
class ScopeProbeController {

  @RequestMapping("/**")
  ResponseEntity<String> any(
      HttpServletRequest request, @RequestBody(required = false) @Nullable String body) {
    return ResponseEntity.ok()
        .header("X-Probe-Tenant", TenantContext.current().orElse(""))
        .header("X-Probe-Length", String.valueOf(request.getContentLengthLong()))
        .body(body == null ? "ok" : body);
  }
}
