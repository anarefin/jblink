package com.jblink.ledger.service.domain;

import java.util.Base64;
import java.util.Optional;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A tenant master key on the wire (A-14, D-8): {@code mk_<tenant_id>_<secret>}. The tenant id is
 * read from the key itself, so a request is routed without a lookup; only the secret is hashed.
 *
 * @param tenantId {@code tnt_<uuid>}
 * @param secret the part checked against {@code tenants.master_key_hash}
 */
public record MasterKey(String tenantId, String secret) {

  /** {@code tnt_<uuid>} never contains {@code _} after its prefix, so the next one ends it. */
  private static final Pattern WIRE = Pattern.compile("^mk_(tnt_[0-9A-Za-z-]+)_(.+)$");

  private static final int SECRET_BYTES = 32;

  /** {@code mk_<tenant_id>_<secret>}. */
  public String value() {
    return "mk_" + tenantId + "_" + secret;
  }

  /** The key, or empty when {@code raw} is not a master key. */
  public static Optional<MasterKey> parse(String raw) {
    Matcher m = WIRE.matcher(raw);
    return m.matches() ? Optional.of(new MasterKey(m.group(1), m.group(2))) : Optional.empty();
  }

  /** A new secret: 32 random bytes, base64url without padding (07 §4.3). */
  public static String generateSecret(Random random) {
    byte[] bytes = new byte[SECRET_BYTES];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  @Override
  public String toString() {
    return "MasterKey[tenantId=" + tenantId + "]";
  }
}
