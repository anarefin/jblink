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

/**
 * A row of {@code ledger.accounts} (02 §2.5). {@code tenant_id} defaults to the bound tenant, as on
 * every RLS table; {@code ledger_id} is the stored ledger id. Accounts are written once, so every
 * column but {@code meta_data} is {@code updatable = false}.
 */
@Entity
@Table(name = "accounts")
public class AccountEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private @Nullable Long id;

  @Generated(event = EventType.INSERT)
  @Column(name = "tenant_id", insertable = false, updatable = false)
  private @Nullable String tenantId;

  @Column(name = "account_id", nullable = false, updatable = false)
  private String accountId;

  @Column(name = "name", nullable = false, updatable = false)
  private String name;

  @Column(name = "number", nullable = false, updatable = false)
  private String number;

  @Column(name = "bank_name", nullable = false, updatable = false)
  private String bankName;

  @Column(name = "currency", nullable = false, updatable = false)
  private String currency;

  @Column(name = "ledger_id", nullable = false, updatable = false)
  private String ledgerId;

  @Column(name = "identity_id", nullable = false, updatable = false)
  private String identityId;

  @Column(name = "balance_id", nullable = false, updatable = false)
  private String balanceId;

  @Generated(event = EventType.INSERT)
  @Column(name = "created_at", insertable = false, updatable = false)
  private @Nullable Instant createdAt;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "meta_data", nullable = false)
  private Map<String, Object> metaData = new LinkedHashMap<>();

  protected AccountEntity() {
    this("", "", "", "", "", "", "", "");
  }

  public AccountEntity(
      String accountId,
      String name,
      String number,
      String bankName,
      String currency,
      String ledgerId,
      String identityId,
      String balanceId) {
    this.accountId = accountId;
    this.name = name;
    this.number = number;
    this.bankName = bankName;
    this.currency = currency;
    this.ledgerId = ledgerId;
    this.identityId = identityId;
    this.balanceId = balanceId;
  }

  public @Nullable Long getId() {
    return id;
  }

  public String getTenantId() {
    if (tenantId == null) {
      throw new IllegalStateException("tenant_id is assigned by the database on insert");
    }
    return tenantId;
  }

  public String getAccountId() {
    return accountId;
  }

  public String getName() {
    return name;
  }

  public String getNumber() {
    return number;
  }

  public String getBankName() {
    return bankName;
  }

  public String getCurrency() {
    return currency;
  }

  public String getLedgerId() {
    return ledgerId;
  }

  public String getIdentityId() {
    return identityId;
  }

  public String getBalanceId() {
    return balanceId;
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
