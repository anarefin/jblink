package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ForbiddenException;
import com.jblink.ledger.persistence.config.AdminDatabase;
import com.jblink.ledger.persistence.repository.TenantRepository;
import com.jblink.ledger.service.KeyProvider;
import com.jblink.ledger.service.TokenizationKeyService;
import com.jblink.ledger.service.domain.PiiTokenizer;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Data keys over the {@code ledger_admin} pool ({@code tenants} is not reachable as {@code
 * ledger_app}). The stored reference is {@code <provider>:<wrapped>}. Unwrapped keys are cached per
 * instance: a reference never changes once stored, so the cache needs no invalidation.
 */
@Service
@Transactional(transactionManager = AdminDatabase.TRANSACTION_MANAGER)
public class TokenizationKeyServiceImpl implements TokenizationKeyService {

  static final String DISABLED =
      "tokenization is disabled: no tokenization key is configured for this tenant";

  private final TenantRepository tenants;
  private final @Nullable KeyProvider provider;
  private final SecureRandom random = new SecureRandom();
  private final Map<String, byte[]> cache = new ConcurrentHashMap<>();

  public TokenizationKeyServiceImpl(
      TenantRepository tenants, ObjectProvider<KeyProvider> provider) {
    this.tenants = tenants;
    this.provider = provider.getIfAvailable();
  }

  @Override
  public byte[] dataKey(String tenantId) {
    byte[] cached = cache.get(tenantId);
    if (cached != null) {
      return cached.clone();
    }
    KeyProvider keys = provider;
    if (keys == null) {
      throw disabled(null);
    }
    Optional<String> stored = tenants.findTokenizationKeyRef(tenantId);
    String ref;
    if (stored.isPresent()) {
      ref = stored.get();
    } else {
      byte[] fresh = new byte[PiiTokenizer.KEY_BYTES];
      random.nextBytes(fresh);
      String candidate = keys.name() + ":" + keys.wrap(fresh, tenantId);
      Arrays.fill(fresh, (byte) 0);
      if (tenants.setTokenizationKeyRefIfAbsent(tenantId, candidate) == 1) {
        ref = candidate;
        AuditLog.event("tokenization_key_created")
            .with("tenant_id", tenantId)
            .with("provider", keys.name())
            .info();
      } else {
        // Another instance stored one first (or the tenant is gone): use whatever is stored.
        ref = tenants.findTokenizationKeyRef(tenantId).orElseThrow(() -> disabled(null));
      }
    }
    byte[] key = unwrap(keys, ref, tenantId);
    cache.put(tenantId, key);
    return key.clone();
  }

  private static byte[] unwrap(KeyProvider keys, String ref, String tenantId) {
    String prefix = keys.name() + ":";
    if (!ref.startsWith(prefix)) {
      throw disabled(null);
    }
    try {
      byte[] key = keys.unwrap(ref.substring(prefix.length()), tenantId);
      if (key.length != PiiTokenizer.KEY_BYTES) {
        throw disabled(null);
      }
      return key;
    } catch (KeyProvider.KeyUnavailableException e) {
      throw disabled(e);
    }
  }

  private static ForbiddenException disabled(@Nullable Throwable cause) {
    return new ForbiddenException(ErrorCode.IDT_TOKENIZATION_DISABLED, DISABLED, null, cause);
  }
}
