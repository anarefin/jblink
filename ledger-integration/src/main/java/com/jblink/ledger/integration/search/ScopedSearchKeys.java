package com.jblink.ledger.integration.search;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.json.JsonMapper;

/**
 * Typesense scoped search keys (07 §3; Typesense {@code generateScopedSearchKey}): {@code
 * base64(base64(hmac_sha256(parentKey, params)) + parentKey[0..4] + params)}. Typesense verifies
 * the digest and applies the embedded parameters to every search made with the key; an embedded
 * {@code filter_by} is AND-ed with the request's own, so a query can never see another tenant's
 * documents.
 *
 * <p>The parent is a search-only key whose value is derived from the admin key, so every instance
 * agrees on it without sharing another secret, and the admin key never leaves the server.
 */
final class ScopedSearchKeys {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String SEARCH_KEY_LABEL = "jblink-ledger-search-key";

  private ScopedSearchKeys() {}

  /** The scoped key restricting searches to {@code tenantId}. */
  static String forTenant(String parentKey, String tenantId) {
    return generate(parentKey, JSON.writeValueAsString(embedded(tenantId)));
  }

  /**
   * The embedded parameters: the tenant filter, and {@code filter_curated_hits=true} so a pinned
   * (curated) hit is filtered too. Embedded values override the request's own.
   */
  private static java.util.Map<String, Object> embedded(String tenantId) {
    java.util.Map<String, Object> params = new java.util.LinkedHashMap<>();
    params.put("filter_by", TenantFilter.of(tenantId));
    params.put("filter_curated_hits", true);
    return params;
  }

  static String generate(String parentKey, String paramsJson) {
    String digest = Base64.getEncoder().encodeToString(hmac(parentKey, paramsJson));
    String raw = digest + parentKey.substring(0, Math.min(4, parentKey.length())) + paramsJson;
    return Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }

  /** The value of the search-only parent key for {@code adminKey}. */
  static String searchKeyValue(String adminKey) {
    return HexFormat.of().formatHex(hmac(SEARCH_KEY_LABEL, adminKey));
  }

  private static byte[] hmac(String key, String message) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HmacSHA256 unavailable", e);
    }
  }
}
