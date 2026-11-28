package com.jblink.ledger.service;

import com.jblink.ledger.service.model.ApiKey;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.service.model.CreatedApiKey;
import com.jblink.ledger.service.model.NewApiKey;
import com.jblink.ledger.service.model.VerifiedApiKey;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Tenant API keys (07 §4.3, 05 §12), a port of Jblink {@code apikey.go}, {@code api/apikeys.go} and
 * {@code database/api_key.go}. Management runs in the bound tenant; {@link #verify} runs before any
 * tenant is known.
 *
 * <p>Owner rules for management: the master key must name an {@code owner} ({@code
 * APIKEY_OWNER_REQUIRED}); an API key manages only its own owner's keys ({@code
 * AUTH_CROSS_OWNER_ACCESS}) and grants only scopes it holds ({@code AUTH_SCOPE_ESCALATION}).
 */
public interface ApiKeyService {

  /**
   * Creates a key: 32 {@code SecureRandom} bytes, base64url; only its prefix and bcrypt hash are
   * stored.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code APIKEY_INVALID} for an
   *     unknown scope
   */
  CreatedApiKey create(Caller caller, NewApiKey request);

  /** The owner's keys, newest first. */
  List<ApiKey> list(Caller caller, @Nullable String owner);

  /**
   * Revokes a key; it stops authenticating at once.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code APIKEY_NOT_FOUND}
   */
  void revoke(Caller caller, String apiKeyId, @Nullable String owner);

  /**
   * Finds the key by prefix in any tenant and checks its bcrypt hash.
   *
   * @throws com.jblink.ledger.common.exception.UnauthorizedException {@code AUTH_INVALID_API_KEY}
   *     for an unknown, wrong or revoked key; {@code AUTH_EXPIRED_API_KEY} past {@code expires_at}
   */
  VerifiedApiKey verify(String key);

  /** Stamps {@code last_used_at} on a key of the bound tenant. */
  void recordUse(String apiKeyId);
}
