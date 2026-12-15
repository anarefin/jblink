package com.jblink.ledger.web.scope;

import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only catch-all endpoint: any path and method that passes the security chain answers 200,
 * echoing the (possibly rewritten) body and the authenticated caller's SPIFFE ID.
 */
@TestComponent
@RestController
class ScopeProbeController {

  @RequestMapping("/**")
  ResponseEntity<String> any(
      HttpServletRequest request, @RequestBody(required = false) @Nullable String body) {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    return ResponseEntity.ok()
        .header("X-Probe-Caller", auth == null ? "" : auth.getName())
        .header("X-Probe-Length", String.valueOf(request.getContentLengthLong()))
        .body(body == null ? "ok" : body);
  }
}
