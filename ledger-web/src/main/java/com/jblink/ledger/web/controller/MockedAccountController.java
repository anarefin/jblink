package com.jblink.ledger.web.controller;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /mocked-account} (05 §8; Jblink {@code generateMockAccount}): a test generator
 * answering {@code {bank_name: "Jblink Bank", account_number}} with a random 10-digit number. It is
 * under the {@code accounts} resource scope (07 §5, the {@code mocked-account} alias).
 */
@RestController
public class MockedAccountController {

  static final String BANK_NAME = "Jblink Bank";
  private static final long LOWEST = 1_000_000_000L;
  private static final long SPAN = 9_000_000_000L;

  private final SecureRandom random = new SecureRandom();

  @GetMapping("/mocked-account")
  public ResponseEntity<Map<String, String>> mockedAccount() {
    Map<String, String> body = new LinkedHashMap<>();
    body.put("bank_name", BANK_NAME);
    body.put("account_number", Long.toString(LOWEST + random.nextLong(SPAN)));
    return ResponseEntity.ok(body);
  }
}
