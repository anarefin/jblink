package com.jblink.ledger.service;

import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Makes one hook call over HTTP (08 §2; implemented in {@code ledger-integration}): a POST of the
 * body to the hook's URL, signed with the tenant secret like a webhook (07 §9), within {@code
 * timeout}.
 */
public interface HookTransport {

  /**
   * One call's answer.
   *
   * @param success the answer was 2xx with a JSON body holding {@code "success": true}
   */
  record Result(int status, boolean success) {}

  /**
   * Posts {@code body} once.
   *
   * @throws RuntimeException on an I/O error or a timeout (no answer)
   */
  Result call(
      String url,
      String body,
      @Nullable String secret,
      Map<String, String> headers,
      Duration timeout);
}
