package com.jblink.ledger.integration.search;

import com.jblink.ledger.service.domain.GeneralLedgerIds;
import com.jblink.ledger.service.domain.SearchCollections;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Identity;
import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.service.model.Reconciliation;
import com.jblink.ledger.service.model.Transaction;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Typesense documents of the ledger's entities (08 §4), as Jblink's {@code HandleNotification}
 * normalizes them: times as epoch seconds, big integers as strings (with an int64 {@code _sort}
 * companion when they fit), required fields filled with their type's zero value, and {@code
 * meta_data} an object. Every document carries {@code tenant_id}; its {@code id} is the entity id,
 * except the general ledger's, which is tenant-qualified because every tenant has one.
 */
final class SearchDocuments {

  private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);
  private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

  private SearchDocuments() {}

  static Map<String, Object> ledger(Ledger l, String tenantId) {
    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("ledger_id", l.ledgerId());
    doc.put("name", l.name());
    doc.put("created_at", epoch(l.createdAt()));
    doc.put("meta_data", l.metaData());
    return finish(
        SearchCollections.LEDGERS,
        doc,
        GeneralLedgerIds.PUBLIC_ID.equals(l.ledgerId())
            ? GeneralLedgerIds.toStored(l.ledgerId(), tenantId)
            : l.ledgerId(),
        tenantId);
  }

  static Map<String, Object> balance(Balance b, String tenantId) {
    Map<String, Object> doc = new LinkedHashMap<>();
    bigInteger(doc, "balance", b.balance());
    bigInteger(doc, "credit_balance", b.creditBalance());
    bigInteger(doc, "debit_balance", b.debitBalance());
    bigInteger(doc, "inflight_balance", b.inflightBalance());
    bigInteger(doc, "inflight_credit_balance", b.inflightCreditBalance());
    bigInteger(doc, "inflight_debit_balance", b.inflightDebitBalance());
    doc.put("version", b.version());
    put(doc, "precision", b.precision());
    doc.put("ledger_id", b.ledgerId());
    put(doc, "identity_id", b.identityId());
    doc.put("balance_id", b.balanceId());
    put(doc, "indicator", b.indicator());
    doc.put("currency", b.currency());
    doc.put("created_at", epoch(b.createdAt()));
    put(doc, "inflight_expires_at", epochOrNull(b.inflightExpiresAt()));
    doc.put("meta_data", b.metaData());
    return finish(SearchCollections.BALANCES, doc, b.balanceId(), tenantId);
  }

  static Map<String, Object> transaction(Transaction t, String tenantId) {
    Map<String, Object> doc = new LinkedHashMap<>();
    bigInteger(doc, "precise_amount", t.preciseAmount());
    doc.put("amount", t.amount());
    doc.put("precision", t.precision());
    doc.put("transaction_id", t.transactionId());
    put(doc, "parent_transaction", t.parentTransaction());
    put(doc, "source", t.source());
    put(doc, "destination", t.destination());
    doc.put("reference", t.reference());
    doc.put("currency", t.currency());
    put(doc, "description", t.description());
    doc.put("status", t.status().name());
    put(doc, "hash", t.hash());
    doc.put("allow_overdraft", t.allowOverdraft());
    doc.put("inflight", t.inflight());
    doc.put("created_at", epoch(t.createdAt()));
    put(doc, "scheduled_for", epochOrNull(t.scheduledFor()));
    put(doc, "inflight_expiry_date", epochOrNull(t.inflightExpiryDate()));
    doc.put("effective_date", epoch(t.effectiveDate()));
    doc.put("meta_data", t.metaData());
    return finish(SearchCollections.TRANSACTIONS, doc, t.transactionId(), tenantId);
  }

  /** An identity as stored: tokenized fields stay tokens (ticket 29). */
  static Map<String, Object> identity(Identity i, String tenantId) {
    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("identity_id", i.identityId());
    put(doc, "identity_type", i.identityType());
    put(doc, "organization_name", i.organizationName());
    put(doc, "category", i.category());
    put(doc, "first_name", i.firstName());
    put(doc, "last_name", i.lastName());
    put(doc, "other_names", i.otherNames());
    put(doc, "gender", i.gender());
    put(doc, "email_address", i.emailAddress());
    put(doc, "phone_number", i.phoneNumber());
    put(doc, "nationality", i.nationality());
    put(doc, "street", i.street());
    put(doc, "country", i.country());
    put(doc, "state", i.state());
    put(doc, "post_code", i.postCode());
    put(doc, "city", i.city());
    LocalDate dob = i.dob();
    if (dob != null) {
      doc.put("dob", dob.atStartOfDay(ZoneOffset.UTC).toEpochSecond());
    }
    doc.put("created_at", epoch(i.createdAt()));
    doc.put("meta_data", i.metaData());
    return finish(SearchCollections.IDENTITIES, doc, i.identityId(), tenantId);
  }

  /**
   * A reconciliation run (08 §4, item 18): Jblink's {@code reconciliations} fields; an unfinished
   * run's {@code completed_at} is 0.
   */
  static Map<String, Object> reconciliation(Reconciliation r, String tenantId) {
    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("reconciliation_id", r.reconciliationId());
    doc.put("upload_id", r.uploadId());
    doc.put("status", r.status());
    doc.put("matched_transactions", r.matchedTransactions());
    doc.put("unmatched_transactions", r.unmatchedTransactions());
    put(doc, "started_at", epochOrNull(r.startedAt()));
    put(doc, "completed_at", epochOrNull(r.completedAt()));
    return finish(SearchCollections.RECONCILIATIONS, doc, r.reconciliationId(), tenantId);
  }

  /** Sets {@code id} and {@code tenant_id} and fills missing required fields (Jblink defaults). */
  static Map<String, Object> finish(
      String collection, Map<String, Object> doc, String id, String tenantId) {
    for (Map<String, Object> field : SearchSchemas.fields(collection)) {
      String name = String.valueOf(field.get("name"));
      if (Boolean.TRUE.equals(field.get("optional")) || name.contains(".")) {
        continue;
      }
      doc.computeIfAbsent(name, n -> zero(String.valueOf(field.get("type"))));
    }
    doc.put("id", id);
    doc.put(TenantFilter.FIELD, tenantId);
    return doc;
  }

  private static Object zero(String type) {
    return switch (type) {
      case "int32", "int64", "float" -> 0L;
      case "bool" -> false;
      case "object" -> Map.of();
      case "string[]" -> java.util.List.of();
      default -> "";
    };
  }

  private static void bigInteger(Map<String, Object> doc, String field, BigInteger value) {
    doc.put(field, value.toString());
    if (value.compareTo(LONG_MIN) >= 0 && value.compareTo(LONG_MAX) <= 0) {
      doc.put(field + SearchSchemas.SORT_SUFFIX, value.longValue());
    }
  }

  private static void put(Map<String, Object> doc, String field, @Nullable Object value) {
    if (value != null) {
      doc.put(field, value);
    }
  }

  private static long epoch(Instant instant) {
    return instant.getEpochSecond();
  }

  private static @Nullable Long epochOrNull(@Nullable Instant instant) {
    return instant == null ? null : instant.getEpochSecond();
  }
}
