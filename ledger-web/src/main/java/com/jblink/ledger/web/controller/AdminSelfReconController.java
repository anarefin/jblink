package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.SelfReconciliationService;
import com.jblink.ledger.web.dto.response.SelfReconResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /admin/self-recon/run} (jledger 12, D-112.1, D-112.2): runs the self-reconciliation
 * of the ledger now and answers 200 with the result, clean or not. Under {@code /admin/**}, so only
 * the admin role reaches it; every other role gets 403 {@code AUTH_INSUFFICIENT_PERMISSIONS}.
 */
@RestController
@RequestMapping("/admin/self-recon/run")
public class AdminSelfReconController {

  private final SelfReconciliationService selfRecon;

  public AdminSelfReconController(SelfReconciliationService selfRecon) {
    this.selfRecon = selfRecon;
  }

  @PostMapping
  public ResponseEntity<SelfReconResponse> run() {
    return ResponseEntity.ok(SelfReconResponse.of(selfRecon.run(null)));
  }
}
