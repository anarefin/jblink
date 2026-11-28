package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.ChainVerificationService;
import com.jblink.ledger.web.dto.response.ChainVerificationResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Platform-admin hash chain verification (03 §13, 07 §1; a new non-Jblink path next to {@code
 * /admin/tenants}): {@code GET /admin/verify-chain[?tenant=<id>]} replays one tenant's chain, or
 * every tenant's, from genesis. It sits under {@code /admin/**}, so only the platform admin reaches
 * it and tenant credentials get 403. The answer is 200 either way; {@code verified} says whether
 * every chain is intact.
 */
@RestController
@RequestMapping("/admin/verify-chain")
public class AdminChainController {

  private final ChainVerificationService verifier;

  public AdminChainController(ChainVerificationService verifier) {
    this.verifier = verifier;
  }

  @GetMapping
  public ResponseEntity<ChainVerificationResponse> verify(
      @RequestParam(name = "tenant", required = false) @Nullable String tenant) {
    String selected = tenant == null || tenant.isBlank() ? null : tenant.trim();
    return ResponseEntity.ok(ChainVerificationResponse.of(verifier.verify(selected)));
  }
}
