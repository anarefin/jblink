package com.jblink.ledger.service.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Where one tenant's webhooks go (08 §1, 07 §3, §9): its {@code webhook_url}, custom headers and
 * the decrypted {@code webhook_secret}. Held only for a delivery; {@link #toString()} never shows
 * the secret or the header values.
 *
 * @param secret {@code null} when the tenant stored none (deliveries are then unsigned)
 */
public record WebhookTarget(
    String tenantId, String url, @Nullable String secret, Map<String, String> headers) {

  public WebhookTarget {
    headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
  }

  @Override
  public String toString() {
    return "WebhookTarget[tenantId=" + tenantId + ", headers=" + headers.keySet() + "]";
  }
}
