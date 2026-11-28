package com.jblink.ledger.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.generator.EventType;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * A row of {@code ledger.api_keys} (02 §2.11). Only the bcrypt hash and the 16-character prefix of
 * the key are stored. {@code tenant_id} comes from the transaction's bound tenant, as for {@link
 * LedgerEntity}.
 */
@Entity
@Table(name = "api_keys")
public class ApiKeyEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private @Nullable Long id;

  @Generated(event = EventType.INSERT)
  @Column(name = "tenant_id", insertable = false, updatable = false)
  private @Nullable String tenantId;

  @Column(name = "api_key_id", nullable = false, updatable = false)
  private String apiKeyId;

  @Column(name = "key_hash", nullable = false, updatable = false)
  private String keyHash;

  @Column(name = "key_prefix", nullable = false, updatable = false)
  private String keyPrefix;

  @Column(nullable = false, updatable = false)
  private String name;

  @Column(name = "owner_id", nullable = false, updatable = false)
  private String ownerId;

  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(nullable = false, updatable = false, columnDefinition = "text[]")
  private String[] scopes;

  @Column(name = "expires_at", nullable = false, updatable = false)
  private Instant expiresAt;

  @Generated(event = EventType.INSERT)
  @Column(name = "created_at", insertable = false, updatable = false)
  private @Nullable Instant createdAt;

  @Column(name = "last_used_at", insertable = false, updatable = false)
  private @Nullable Instant lastUsedAt;

  @Column(name = "is_revoked", nullable = false)
  private boolean revoked;

  @Column(name = "revoked_at")
  private @Nullable Instant revokedAt;

  protected ApiKeyEntity() {
    this.apiKeyId = "";
    this.keyHash = "";
    this.keyPrefix = "";
    this.name = "";
    this.ownerId = "";
    this.scopes = new String[0];
    this.expiresAt = Instant.EPOCH;
  }

  public ApiKeyEntity(
      String apiKeyId,
      String keyHash,
      String keyPrefix,
      String name,
      String ownerId,
      List<String> scopes,
      Instant expiresAt) {
    this.apiKeyId = apiKeyId;
    this.keyHash = keyHash;
    this.keyPrefix = keyPrefix;
    this.name = name;
    this.ownerId = ownerId;
    this.scopes = scopes.toArray(String[]::new);
    this.expiresAt = expiresAt;
  }

  public String getTenantId() {
    if (tenantId == null) {
      throw new IllegalStateException("tenant_id is assigned by the database on insert");
    }
    return tenantId;
  }

  public String getApiKeyId() {
    return apiKeyId;
  }

  public String getKeyHash() {
    return keyHash;
  }

  public String getKeyPrefix() {
    return keyPrefix;
  }

  public String getName() {
    return name;
  }

  public String getOwnerId() {
    return ownerId;
  }

  public List<String> getScopes() {
    return List.of(scopes);
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public @Nullable Instant getCreatedAt() {
    return createdAt;
  }

  public @Nullable Instant getLastUsedAt() {
    return lastUsedAt;
  }

  public boolean isRevoked() {
    return revoked;
  }

  public @Nullable Instant getRevokedAt() {
    return revokedAt;
  }

  /** Marks the key revoked; it never authenticates again. */
  public void revoke(Instant at) {
    if (!revoked) {
      this.revoked = true;
      this.revokedAt = at;
    }
  }
}
