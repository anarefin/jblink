package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.ChainVerificationService;
import com.jblink.ledger.web.dto.response.ChainVerificationResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin hash chain verification (03 §13, 07 §1; a non-Jblink path): {@code GET /admin/verify-chain}
 * replays the ledger's chain from genesis. It sits under {@code /admin/**}, so only the admin role
 * reaches it. The answer is 200 either way; {@code verified} says whether the chain is intact.
 */
@RestController
@RequestMapping("/admin/verify-chain")
public class AdminChainController {

  private final ChainVerificationService verifier;

  public AdminChainController(ChainVerificationService verifier) {
    this.verifier = verifier;
  }

  @GetMapping
  public ResponseEntity<ChainVerificationResponse> verify() {
    return ResponseEntity.ok(ChainVerificationResponse.of(verifier.verify()));
  }
}
