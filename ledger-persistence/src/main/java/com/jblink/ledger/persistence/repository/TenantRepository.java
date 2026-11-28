package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.config.AdminDatabase;
import com.jblink.ledger.persistence.entity.TenantRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code ledger.tenants} and the per-tenant seed rows (02 §2.1, §4), over the {@code ledger_admin}
 * pool. Callers run inside {@link AdminDatabase#TRANSACTION_MANAGER} transactions.
 */
@Repository
public class TenantRepository {

  /** The general ledger's stored id (02 §2.2): {@code general_ledger_id:<tenant_id>}. */
  public static final String GENERAL_LEDGER_PREFIX = "general_ledger_id:";

  public static final String GENERAL_LEDGER_NAME = "General Ledger";

  private static final String COLUMNS =
      "tenant_id, name, status, master_key_hash, webhook_url, webhook_secret, webhook_headers,"
          + " settings, created_at";

  private static final TypeReference<Map<String, String>> HEADERS = new TypeReference<>() {};
  private static final TypeReference<Map<String, Object>> SETTINGS = new TypeReference<>() {};
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final JdbcClient jdbc;

  public TenantRepository(AdminDatabase adminDatabase) {
    this.jdbc = JdbcClient.create(adminDatabase.dataSource());
  }

  public void insert(TenantRow tenant) {
    jdbc.sql(
            "INSERT INTO ledger.tenants ("
                + COLUMNS
                + ")"
                + " VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?)")
        .param(tenant.tenantId())
        .param(tenant.name())
        .param(tenant.status())
        .param(tenant.masterKeyHash())
        .param(tenant.webhookUrl())
        .param(tenant.webhookSecret())
        .param(JSON.writeValueAsString(tenant.webhookHeaders()))
        .param(JSON.writeValueAsString(tenant.settings()))
        .param(OffsetDateTime.ofInstant(tenant.createdAt(), ZoneOffset.UTC))
        .update();
  }

  /** Seeds the tenant's general ledger (02 §4, ID-3) in the caller's transaction. */
  public void insertGeneralLedger(String tenantId) {
    jdbc.sql("INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, ?)")
        .params(tenantId, GENERAL_LEDGER_PREFIX + tenantId, GENERAL_LEDGER_NAME)
        .update();
  }

  /** Seeds the tenant's hash chain at genesis (02 §2.10, §4) in the caller's transaction. */
  public void insertChainState(String tenantId) {
    jdbc.sql("INSERT INTO ledger.chain_state (tenant_id) VALUES (?) ON CONFLICT DO NOTHING")
        .param(tenantId)
        .update();
  }

  public Optional<TenantRow> findById(String tenantId) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM ledger.tenants WHERE tenant_id = ?")
        .param(tenantId)
        .query(TenantRepository::map)
        .optional();
  }

  /** Newest first. */
  public List<TenantRow> findAll(int limit, int offset) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM ledger.tenants"
                + " ORDER BY created_at DESC, tenant_id LIMIT ? OFFSET ?")
        .params(limit, offset)
        .query(TenantRepository::map)
        .list();
  }

  public long count() {
    return jdbc.sql("SELECT count(*) FROM ledger.tenants").query(Long.class).single();
  }

  /** Writes the mutable columns; returns the number of rows changed. */
  public int update(TenantRow tenant) {
    return jdbc.sql(
            "UPDATE ledger.tenants SET status = ?, webhook_url = ?, webhook_secret = ?,"
                + " webhook_headers = ?::jsonb, settings = ?::jsonb WHERE tenant_id = ?")
        .param(tenant.status())
        .param(tenant.webhookUrl())
        .param(tenant.webhookSecret())
        .param(JSON.writeValueAsString(tenant.webhookHeaders()))
        .param(JSON.writeValueAsString(tenant.settings()))
        .param(tenant.tenantId())
        .update();
  }

  public int updateMasterKeyHash(String tenantId, String masterKeyHash) {
    return jdbc.sql("UPDATE ledger.tenants SET master_key_hash = ? WHERE tenant_id = ?")
        .params(masterKeyHash, tenantId)
        .update();
  }

  /**
   * The tenant's wrapped tokenization data key (02 §2.1, 07 §8), {@code <provider>:<wrapped>};
   * empty when none was created yet or the tenant does not exist.
   */
  public Optional<String> findTokenizationKeyRef(String tenantId) {
    return jdbc.sql("SELECT tokenization_key_ref FROM ledger.tenants WHERE tenant_id = ?")
        .param(tenantId)
        .query((rs, row) -> Optional.ofNullable(rs.getString(1)))
        .optional()
        .flatMap(ref -> ref);
  }

  /**
   * Stores the wrapped data key unless the tenant already has one, so concurrent first uses keep a
   * single key.
   *
   * @return 1 if this call stored it, 0 if a key was already there
   */
  public int setTokenizationKeyRefIfAbsent(String tenantId, String keyRef) {
    return jdbc.sql(
            "UPDATE ledger.tenants SET tokenization_key_ref = ?"
                + " WHERE tenant_id = ? AND tokenization_key_ref IS NULL")
        .params(keyRef, tenantId)
        .update();
  }

  /**
   * Serialises first-start bootstrap across instances: a transaction-scoped advisory lock, released
   * at commit or rollback.
   */
  public void lockBootstrap() {
    jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtext('ledger.bootstrap-tenant'))) l")
        .query(Integer.class)
        .single();
  }

  private static TenantRow map(ResultSet rs, int row) throws SQLException {
    OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
    return new TenantRow(
        rs.getString("tenant_id"),
        rs.getString("name"),
        rs.getString("status"),
        rs.getString("master_key_hash"),
        rs.getString("webhook_url"),
        rs.getString("webhook_secret"),
        JSON.readValue(rs.getString("webhook_headers"), HEADERS),
        JSON.readValue(rs.getString("settings"), SETTINGS),
        createdAt.toInstant());
  }
}
