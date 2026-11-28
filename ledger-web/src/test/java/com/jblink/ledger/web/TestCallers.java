package com.jblink.ledger.web;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;

import com.jblink.ledger.security.context.LedgerAuthentication;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Authenticated callers for slice tests. Every tenant request passes the central scope table (07
 * §5), which only knows ledger credentials, so tests authenticate as a tenant master key.
 */
public final class TestCallers {

  private TestCallers() {}

  /** The master key of tenant {@code tnt_<name>}, which may call any path. */
  public static RequestPostProcessor user(String name) {
    return authentication(LedgerAuthentication.masterKey("tnt_" + name));
  }
}
