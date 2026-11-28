package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ForbiddenException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.config.AdminDatabase;
import com.jblink.ledger.persistence.entity.TenantRow;
import com.jblink.ledger.persistence.repository.TenantRepository;
import com.jblink.ledger.service.OutboundUrlPolicy;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.TenancyProperties;
import com.jblink.ledger.service.domain.AtRestCipher;
import com.jblink.ledger.service.domain.MasterKey;
import com.jblink.ledger.service.model.CreatedTenant;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.service.model.TenantPatch;
import com.jblink.ledger.service.model.TenantStatus;
import com.jblink.ledger.service.model.TenantStatusChanged;
import com.jblink.ledger.service.model.WebhookTarget;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCrypt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tenants (07 §1) over the {@code ledger_admin} transaction manager. Master keys are {@code
 * mk_<tenant_id>_<secret>} (A-14); only the bcrypt hash of the secret is stored and verification
 * compares hashes in constant time (07 §4.3). Webhook secrets are sealed with {@link AtRestCipher}.
 */
@Service
@Transactional(transactionManager = AdminDatabase.TRANSACTION_MANAGER)
public class TenantServiceImpl implements TenantService {

  static final String INVALID_KEY = "invalid API key";
  static final String SUSPENDED = "tenant is suspended";
  static final String NOT_FOUND = "tenant not found";

  /** bcrypt reads at most 72 bytes; longer secrets would be silently truncated. */
  private static final int MAX_SECRET_BYTES = 72;

  private static final int MIN_SUPPLIED_SECRET_CHARS = 16;

  private final TenantRepository repository;
  private final IdGenerator ids;
  private final Clock clock;
  private final SecureRandom random = new SecureRandom();
  private final @Nullable AtRestCipher cipher;
  private final int bcryptCost;
  private final ApplicationEventPublisher events;
  private final ObjectProvider<OutboundUrlPolicy> urlPolicy;

  /** Verified against when the tenant is unknown, so the response time does not reveal it. */
  private final String decoyHash;

  public TenantServiceImpl(
      TenantRepository repository,
      IdGenerator ids,
      Clock clock,
      TenancyProperties properties,
      ApplicationEventPublisher events,
      ObjectProvider<OutboundUrlPolicy> urlPolicy) {
    this.repository = repository;
    this.urlPolicy = urlPolicy;
    this.events = events;
    this.ids = ids;
    this.clock = clock;
    String key = properties.atRestEncryptionKey();
    this.cipher = key == null || key.isBlank() ? null : AtRestCipher.fromBase64Key(key, random);
    this.bcryptCost = properties.masterKeyBcryptCost();
    this.decoyHash = hash(MasterKey.generateSecret(random));
  }

  @Override
  public CreatedTenant create(NewTenant tenant) {
    requireAllowedWebhookUrl(tenant.webhookUrl());
    CreatedTenant created = insert(tenant);
    AuditLog.event("tenant_created")
        .with("tenant_id", created.tenant().tenantId())
        .with("actor", "platform_admin")
        .info();
    return created;
  }

  @Override
  @Transactional(transactionManager = AdminDatabase.TRANSACTION_MANAGER, readOnly = true)
  public List<Tenant> list(int limit, int offset) {
    return repository.findAll(limit, offset).stream().map(TenantServiceImpl::toModel).toList();
  }

  @Override
  @Transactional(transactionManager = AdminDatabase.TRANSACTION_MANAGER, readOnly = true)
  public Tenant get(String tenantId) {
    return toModel(load(tenantId));
  }

  @Override
  public Tenant update(String tenantId, TenantPatch patch) {
    requireAllowedWebhookUrl(patch.webhookUrl());
    TenantRow current = load(tenantId);
    TenantStatus status = patch.status() == null ? status(current) : patch.status();
    String webhookUrl =
        patch.webhookUrl() == null ? current.webhookUrl() : emptyToNull(patch.webhookUrl());
    String webhookSecret =
        patch.webhookSecret() == null
            ? current.webhookSecret()
            : seal(emptyToNull(patch.webhookSecret()), tenantId);
    Map<String, String> headers =
        patch.webhookHeaders() == null ? current.webhookHeaders() : patch.webhookHeaders();
    Map<String, Object> settings = patch.settings() == null ? current.settings() : patch.settings();
    repository.update(
        new TenantRow(
            tenantId,
            current.name(),
            status.name(),
            current.masterKeyHash(),
            webhookUrl,
            webhookSecret,
            headers,
            settings,
            current.createdAt()));
    if (status != status(current)) {
      events.publishEvent(new TenantStatusChanged(tenantId, status));
    }
    AuditLog.event("tenant_updated")
        .with("tenant_id", tenantId)
        .with("actor", "platform_admin")
        .with("status", status)
        .with("webhook_secret_changed", patch.webhookSecret() != null)
        .info();
    return toModel(load(tenantId));
  }

  @Override
  public String rotateMasterKey(String tenantId) {
    load(tenantId);
    String secret = MasterKey.generateSecret(random);
    repository.updateMasterKeyHash(tenantId, hash(secret));
    AuditLog.event("tenant_master_key_rotated")
        .with("tenant_id", tenantId)
        .with("actor", "platform_admin")
        .info();
    return new MasterKey(tenantId, secret).value();
  }

  @Override
  @Transactional(transactionManager = AdminDatabase.TRANSACTION_MANAGER, readOnly = true)
  public String authenticateMasterKey(String masterKey) {
    Optional<MasterKey> parsed = MasterKey.parse(masterKey);
    if (parsed.isEmpty() || tooLong(parsed.get().secret())) {
      throw invalidKey();
    }
    MasterKey key = parsed.get();
    Optional<TenantRow> tenant = repository.findById(key.tenantId());
    String storedHash = tenant.map(TenantRow::masterKeyHash).orElse(null);
    boolean matches = verify(key.secret(), storedHash == null ? decoyHash : storedHash);
    if (tenant.isEmpty() || storedHash == null || !matches) {
      throw invalidKey();
    }
    if (status(tenant.get()) == TenantStatus.SUSPENDED) {
      throw new ForbiddenException(ErrorCode.TENANT_SUSPENDED, SUSPENDED);
    }
    return key.tenantId();
  }

  @Override
  public Optional<CreatedTenant> bootstrapDefaultTenant(String name, String masterKeySecret) {
    repository.lockBootstrap();
    if (repository.count() > 0) {
      return Optional.empty();
    }
    CreatedTenant created = insert(NewTenant.named(name, masterKeySecret));
    AuditLog.event("tenant_created")
        .with("tenant_id", created.tenant().tenantId())
        .with("actor", "bootstrap")
        .info();
    return Optional.of(created);
  }

  private CreatedTenant insert(NewTenant tenant) {
    String supplied = tenant.masterKey();
    if (supplied != null) {
      validateSuppliedSecret(supplied);
    }
    String secret = supplied != null ? supplied : MasterKey.generateSecret(random);
    String tenantId = ids.next("tnt");
    repository.insert(
        new TenantRow(
            tenantId,
            tenant.name(),
            TenantStatus.ACTIVE.name(),
            hash(secret),
            emptyToNull(tenant.webhookUrl()),
            seal(emptyToNull(tenant.webhookSecret()), tenantId),
            tenant.webhookHeaders(),
            tenant.settings(),
            clock.instant()));
    repository.insertGeneralLedger(tenantId);
    repository.insertChainState(tenantId);
    return new CreatedTenant(toModel(load(tenantId)), new MasterKey(tenantId, secret).value());
  }

  /**
   * Items 7/10 (07 §10): a tenant-set {@code webhook_url} must be a public http(s) target. Checked
   * again, and the connection pinned, on every send.
   */
  private void requireAllowedWebhookUrl(@Nullable String url) {
    if (url == null || url.isBlank()) {
      return;
    }
    OutboundUrlPolicy policy = urlPolicy.getIfAvailable();
    if (policy != null && !policy.allows(url)) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR,
          "webhook_url must be an http or https URL of a public host");
    }
  }

  private static void validateSuppliedSecret(String secret) {
    if (secret.length() < MIN_SUPPLIED_SECRET_CHARS
        || tooLong(secret)
        || !secret.chars().allMatch(c -> c > ' ' && c < 0x7f)) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR,
          "master_key must be 16 to 72 printable ASCII characters without spaces");
    }
  }

  @Override
  @Transactional(transactionManager = AdminDatabase.TRANSACTION_MANAGER, readOnly = true)
  public Optional<WebhookTarget> webhookTarget(String tenantId) {
    Optional<TenantRow> found = repository.findById(tenantId);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    TenantRow row = found.get();
    String url = row.webhookUrl();
    if (url == null || url.isBlank()) {
      return Optional.empty();
    }
    return Optional.of(
        new WebhookTarget(
            tenantId, url, unseal(row.webhookSecret(), tenantId), row.webhookHeaders()));
  }

  @Override
  @Transactional(transactionManager = AdminDatabase.TRANSACTION_MANAGER, readOnly = true)
  public Optional<String> signingSecret(String tenantId) {
    return repository.findById(tenantId).map(row -> unseal(row.webhookSecret(), tenantId));
  }

  private @Nullable String unseal(@Nullable String stored, String tenantId) {
    if (stored == null) {
      return null;
    }
    if (cipher == null) {
      throw new IllegalStateException(
          "webhook_secret cannot be read: no at-rest encryption key is configured");
    }
    return cipher.decrypt(stored, tenantId);
  }

  private @Nullable String seal(@Nullable String plaintext, String tenantId) {
    if (plaintext == null) {
      return null;
    }
    if (cipher == null) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR,
          "webhook_secret cannot be stored: no at-rest encryption key is configured"
              + " (ledger.tenancy.at-rest-encryption-key)");
    }
    return cipher.encrypt(plaintext, tenantId);
  }

  private TenantRow load(String tenantId) {
    return repository
        .findById(tenantId)
        .orElseThrow(() -> new NotFoundException(ErrorCode.TENANT_NOT_FOUND, NOT_FOUND));
  }

  private String hash(String secret) {
    return BCrypt.hashpw(secret, BCrypt.gensalt(bcryptCost, random));
  }

  /** Re-hashes with the stored salt and compares in constant time (07 §4.3). */
  private static boolean verify(String secret, String storedHash) {
    try {
      byte[] actual = BCrypt.hashpw(secret, storedHash).getBytes(StandardCharsets.UTF_8);
      return MessageDigest.isEqual(actual, storedHash.getBytes(StandardCharsets.UTF_8));
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private static boolean tooLong(String secret) {
    return secret.getBytes(StandardCharsets.UTF_8).length > MAX_SECRET_BYTES;
  }

  private static UnauthorizedException invalidKey() {
    return new UnauthorizedException(ErrorCode.AUTH_INVALID_API_KEY, INVALID_KEY);
  }

  private static TenantStatus status(TenantRow row) {
    return TenantStatus.valueOf(row.status());
  }

  private static @Nullable String emptyToNull(@Nullable String value) {
    return value == null || value.isEmpty() ? null : value;
  }

  private static Tenant toModel(TenantRow row) {
    return new Tenant(
        row.tenantId(),
        row.name(),
        status(row),
        row.webhookUrl(),
        row.webhookSecret() != null,
        row.webhookHeaders(),
        row.settings(),
        row.createdAt());
  }
}
