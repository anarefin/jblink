package com.jblink.ledger.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;
import org.jspecify.annotations.Nullable;

/**
 * A row of {@code ledger.hooks} (02 §2.12, ticket 27). {@code tenant_id} comes from the
 * transaction's bound tenant. {@code last_run} / {@code last_success} are written only by {@link
 * com.jblink.ledger.persistence.repository.HookRepository#recordRun}, never by dirty checking.
 */
@Entity
@Table(name = "hooks")
public class HookEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private @Nullable Long id;

  @Generated(event = EventType.INSERT)
  @Column(name = "tenant_id", insertable = false, updatable = false)
  private @Nullable String tenantId;

  @Column(name = "hook_id", nullable = false, updatable = false)
  private String hookId;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private String url;

  @Column(nullable = false)
  private String type;

  @Column(nullable = false)
  private boolean active;

  @Column(name = "timeout_seconds", nullable = false)
  private int timeoutSeconds;

  @Column(name = "retry_count", nullable = false)
  private int retryCount;

  @Generated(event = EventType.INSERT)
  @Column(name = "created_at", insertable = false, updatable = false)
  private @Nullable Instant createdAt;

  @Column(name = "last_run", insertable = false, updatable = false)
  private @Nullable Instant lastRun;

  @Column(name = "last_success", insertable = false, updatable = false)
  private @Nullable Instant lastSuccess;

  protected HookEntity() {
    this.hookId = "";
    this.name = "";
    this.url = "";
    this.type = "";
  }

  public HookEntity(
      String hookId,
      String name,
      String url,
      String type,
      boolean active,
      int timeoutSeconds,
      int retryCount) {
    this.hookId = hookId;
    this.name = name;
    this.url = url;
    this.type = type;
    this.active = active;
    this.timeoutSeconds = timeoutSeconds;
    this.retryCount = retryCount;
  }

  /** Replaces the configurable fields (PUT); the id, creation time and run history stay. */
  public void replace(
      String name, String url, String type, boolean active, int timeoutSeconds, int retryCount) {
    this.name = name;
    this.url = url;
    this.type = type;
    this.active = active;
    this.timeoutSeconds = timeoutSeconds;
    this.retryCount = retryCount;
  }

  public @Nullable Long getId() {
    return id;
  }

  public @Nullable String getTenantId() {
    return tenantId;
  }

  public String getHookId() {
    return hookId;
  }

  public String getName() {
    return name;
  }

  public String getUrl() {
    return url;
  }

  public String getType() {
    return type;
  }

  public boolean isActive() {
    return active;
  }

  public int getTimeoutSeconds() {
    return timeoutSeconds;
  }

  public int getRetryCount() {
    return retryCount;
  }

  public @Nullable Instant getCreatedAt() {
    return createdAt;
  }

  public @Nullable Instant getLastRun() {
    return lastRun;
  }

  public @Nullable Instant getLastSuccess() {
    return lastSuccess;
  }
}
