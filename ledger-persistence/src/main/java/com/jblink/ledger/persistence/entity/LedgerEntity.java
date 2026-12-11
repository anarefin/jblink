package com.jblink.ledger.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.generator.EventType;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/** A row of {@code ledger.ledgers} (02 §2.2). */
@Entity
@Table(name = "ledgers")
public class LedgerEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private @Nullable Long id;

  @Column(name = "ledger_id", nullable = false, updatable = false)
  private String ledgerId;

  @Column(nullable = false)
  private String name;

  @Generated(event = EventType.INSERT)
  @Column(name = "created_at", insertable = false, updatable = false)
  private @Nullable Instant createdAt;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "meta_data", nullable = false)
  private Map<String, Object> metaData = new LinkedHashMap<>();

  protected LedgerEntity() {
    this.ledgerId = "";
    this.name = "";
  }

  public LedgerEntity(String ledgerId, String name) {
    this.ledgerId = ledgerId;
    this.name = name;
  }

  public @Nullable Long getId() {
    return id;
  }

  public String getLedgerId() {
    return ledgerId;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public @Nullable Instant getCreatedAt() {
    return createdAt;
  }

  public Map<String, Object> getMetaData() {
    return metaData;
  }

  public void setMetaData(Map<String, Object> metaData) {
    this.metaData = new LinkedHashMap<>(metaData);
  }
}
