package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ForbiddenException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.ApiKeyEntity;
import com.jblink.ledger.persistence.repository.ApiKeyRepository;
import com.jblink.ledger.service.ApiKeyService;
import com.jblink.ledger.service.domain.MasterKey;
import com.jblink.ledger.service.domain.Scopes;
import com.jblink.ledger.service.model.ApiKey;
import com.jblink.ledger.service.model.ApiKeyRevoked;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.service.model.CreatedApiKey;
import com.jblink.ledger.service.model.NewApiKey;
import com.jblink.ledger.service.model.VerifiedApiKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCrypt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * API keys (07 §4.3) over the {@code ledger_app} role: management under RLS in the bound tenant,
 * verification through the {@code SECURITY DEFINER} prefix lookup. Keys are 32 random bytes,
 * base64url without padding; the stored record holds the first {@value #PREFIX_LENGTH} characters
 * and a bcrypt hash (cost {@value #BCRYPT_COST}).
 */
@Service
@Transactional
public class ApiKeyServiceImpl implements ApiKeyService {

  static final int PREFIX_LENGTH = 16;
  static final int BCRYPT_COST = 10;

  static final String INVALID_KEY = "invalid API key";
  static final String EXPIRED_KEY = "API key is expired";
  static final String NOT_FOUND = "API key not found";
  static final String OWNER_REQUIRED = "owner is required";
  static final String CROSS_OWNER = "cannot manage API keys for another owner";
  static final String ESCALATION = "cannot grant scopes broader than caller";
  static final String EXPIRES_IN_PAST = "expires_at must be in the future";
  static final String OUTLIVES_PARENT = "expires_at cannot be later than the calling key's expiry";

  /** bcrypt reads at most 72 bytes; a longer presented key is never one of ours. */
  private static final int MAX_KEY_BYTES = 72;

  private final ApiKeyRepository repository;
  private final IdGenerator ids;
  private final Clock clock;
  private final ApplicationEventPublisher events;
  private final SecureRandom random = new SecureRandom();

  /** Checked when no candidate matches the prefix, so timing does not reveal unknown prefixes. */
  private final String decoyHash;

  public ApiKeyServiceImpl(
      ApiKeyRepository repository, IdGenerator ids, Clock clock, ApplicationEventPublisher events) {
    this.repository = repository;
    this.ids = ids;
    this.clock = clock;
    this.events = events;
    this.decoyHash = BCrypt.hashpw(generateKey(), BCrypt.gensalt(BCRYPT_COST, random));
  }

  @Override
  public CreatedApiKey create(Caller caller, NewApiKey request) {
    String owner = resolveOwner(caller, request.owner());
    if (caller instanceof Caller.ApiKey key && !Scopes.canGrant(key.scopes(), request.scopes())) {
      throw new ForbiddenException(ErrorCode.AUTH_SCOPE_ESCALATION, ESCALATION);
    }
    for (String scope : request.scopes()) {
      if (!Scopes.isValid(scope)) {
        throw new ValidationException(ErrorCode.APIKEY_INVALID, "invalid scope: " + scope);
      }
    }
    // PostgreSQL keeps microseconds: compare and store what will be read back.
    Instant expiresAt = request.expiresAt().truncatedTo(ChronoUnit.MICROS);
    validateExpiry(caller, expiresAt);
    String key = generateKey();
    ApiKeyEntity saved =
        repository.saveAndFlush(
            new ApiKeyEntity(
                ids.next("api_key"),
                BCrypt.hashpw(key, BCrypt.gensalt(BCRYPT_COST, random)),
                key.substring(0, PREFIX_LENGTH),
                request.name(),
                owner,
                request.scopes(),
                expiresAt));
    AuditLog.event("api_key_created")
        .with("tenant_id", TenantContext.current().orElse(null))
        .with("api_key_id", saved.getApiKeyId())
        .with("owner_id", owner)
        .with("scopes", String.join(",", request.scopes()))
        .with("actor", caller.getName())
        .info();
    return new CreatedApiKey(toModel(saved), key);
  }

  @Override
  @Transactional(readOnly = true)
  public List<ApiKey> list(Caller caller, @Nullable String owner) {
    return repository.findByOwnerIdOrderByCreatedAtDesc(resolveOwner(caller, owner)).stream()
        .map(ApiKeyServiceImpl::toModel)
        .toList();
  }

  @Override
  public void revoke(Caller caller, String apiKeyId, @Nullable String owner) {
    String resolved = resolveOwner(caller, owner);
    ApiKeyEntity key =
        repository
            .findByApiKeyId(apiKeyId)
            .orElseThrow(() -> new NotFoundException(ErrorCode.APIKEY_NOT_FOUND, NOT_FOUND));
    if (!key.getOwnerId().equals(resolved)) {
      if (caller instanceof Caller.MasterKey) {
        throw new NotFoundException(ErrorCode.APIKEY_NOT_FOUND, NOT_FOUND);
      }
      throw new ForbiddenException(ErrorCode.AUTH_CROSS_OWNER_ACCESS, CROSS_OWNER);
    }
    key.revoke(clock.instant());
    events.publishEvent(new ApiKeyRevoked(key.getKeyPrefix()));
    AuditLog.event("api_key_revoked")
        .with("tenant_id", TenantContext.current().orElse(null))
        .with("api_key_id", apiKeyId)
        .with("owner_id", resolved)
        .with("actor", caller.getName())
        .info();
  }

  @Override
  @Transactional(readOnly = true)
  public VerifiedApiKey verify(String key) {
    if (key.getBytes(StandardCharsets.UTF_8).length > MAX_KEY_BYTES) {
      throw invalid();
    }
    String prefix = key.length() > PREFIX_LENGTH ? key.substring(0, PREFIX_LENGTH) : key;
    List<ApiKeyEntity> candidates = repository.findCandidatesByPrefix(prefix);
    if (candidates.isEmpty()) {
      matches(key, decoyHash);
      throw invalid();
    }
    ApiKeyEntity found =
        candidates.stream().filter(c -> matches(key, c.getKeyHash())).findFirst().orElse(null);
    if (found == null || found.isRevoked()) {
      throw invalid();
    }
    if (!clock.instant().isBefore(found.getExpiresAt())) {
      throw new UnauthorizedException(ErrorCode.AUTH_EXPIRED_API_KEY, EXPIRED_KEY);
    }
    return new VerifiedApiKey(
        found.getApiKeyId(),
        found.getTenantId(),
        found.getOwnerId(),
        found.getScopes(),
        found.getExpiresAt(),
        found.getKeyPrefix());
  }

  @Override
  public void recordUse(String apiKeyId) {
    repository.touchLastUsed(apiKeyId, clock.instant());
  }

  /**
   * {@code expires_at} must be in the future, and a key created by an API key may not outlive it,
   * so a short-lived key cannot mint itself a longer-lived successor.
   */
  private void validateExpiry(Caller caller, Instant expiresAt) {
    if (!expiresAt.isAfter(clock.instant())) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, EXPIRES_IN_PAST);
    }
    if (caller instanceof Caller.ApiKey key && expiresAt.isAfter(key.expiresAt())) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, OUTLIVES_PARENT);
    }
  }

  /** Port of Jblink {@code resolveAPIKeyOwner}. */
  private static String resolveOwner(Caller caller, @Nullable String requested) {
    String owner = requested == null || requested.isBlank() ? null : requested;
    return switch (caller) {
      case Caller.MasterKey m -> {
        if (owner == null) {
          throw new ValidationException(ErrorCode.APIKEY_OWNER_REQUIRED, OWNER_REQUIRED);
        }
        yield owner;
      }
      case Caller.ApiKey k -> {
        if (owner != null && !owner.equals(k.ownerId())) {
          throw new ForbiddenException(ErrorCode.AUTH_CROSS_OWNER_ACCESS, CROSS_OWNER);
        }
        yield k.ownerId();
      }
    };
  }

  /**
   * 32 random bytes, base64url without padding. A key never starts like a master key ({@code mk_}),
   * so the two kinds are told apart without a lookup.
   */
  private String generateKey() {
    String key;
    do {
      key = MasterKey.generateSecret(random);
    } while (key.startsWith("mk_"));
    return key;
  }

  /** Re-hashes with the stored salt and compares in constant time. */
  private static boolean matches(String key, String storedHash) {
    try {
      byte[] actual = BCrypt.hashpw(key, storedHash).getBytes(StandardCharsets.UTF_8);
      return MessageDigest.isEqual(actual, storedHash.getBytes(StandardCharsets.UTF_8));
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private static UnauthorizedException invalid() {
    return new UnauthorizedException(ErrorCode.AUTH_INVALID_API_KEY, INVALID_KEY);
  }

  private static ApiKey toModel(ApiKeyEntity e) {
    return new ApiKey(
        e.getApiKeyId(),
        e.getName(),
        e.getOwnerId(),
        e.getScopes(),
        e.getExpiresAt(),
        Objects.requireNonNull(e.getCreatedAt(), "created_at"),
        e.getLastUsedAt(),
        e.isRevoked(),
        e.getRevokedAt());
  }
}
