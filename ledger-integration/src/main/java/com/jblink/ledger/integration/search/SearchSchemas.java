package com.jblink.ledger.integration.search;

import com.jblink.ledger.service.domain.SearchCollections;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Typesense collection schemas (08 §4), ported from Blnk {@code internal/search/search.go} with
 * these changes:
 *
 * <ul>
 *   <li>every collection has a {@code tenant_id} string facet (07 §3);
 *   <li>each big integer stays a string and gains an optional int64 {@code <field>_sort} companion,
 *       set only when the value fits in 64 bits;
 *   <li>references are {@code async_reference}, so a document never waits for the one it names;
 *       {@code balances.ledger_id} is not a reference, because the general ledger's public id
 *       {@code general_ledger_id} is shared by every tenant.
 * </ul>
 */
final class SearchSchemas {

  static final String SORT_SUFFIX = "_sort";

  /** Referenced collections first, as Typesense requires. */
  static final List<String> CREATION_ORDER =
      List.of(
          SearchCollections.LEDGERS,
          SearchCollections.IDENTITIES,
          SearchCollections.BALANCES,
          SearchCollections.TRANSACTIONS,
          SearchCollections.RECONCILIATIONS);

  private record Config(
      Map<String, Object> schema, String idField, List<String> timeFields, List<String> bigInts) {}

  private static final Map<String, Config> CONFIGS = new HashMap<>();

  static {
    CONFIGS.put(
        SearchCollections.LEDGERS,
        new Config(
            schema(
                SearchCollections.LEDGERS,
                "created_at",
                true,
                List.of(
                    field("ledger_id", "string"),
                    field("name", "string"),
                    field("created_at", "int64"),
                    optional(field("meta_data", "object")))),
            "ledger_id",
            List.of("created_at"),
            List.of()));
    List<String> balanceInts =
        List.of(
            "balance",
            "credit_balance",
            "debit_balance",
            "inflight_balance",
            "inflight_credit_balance",
            "inflight_debit_balance");
    List<Map<String, Object>> balanceFields = new ArrayList<>();
    for (String f : balanceInts) {
      balanceFields.add(field(f, "string"));
      balanceFields.add(sortCompanion(f));
    }
    balanceFields.addAll(
        List.of(
            field("version", "int64"),
            field("precision", "float"),
            field("ledger_id", "string"),
            reference(optional(field("identity_id", "string")), "identities.identity_id"),
            field("balance_id", "string"),
            field("indicator", "string"),
            field("currency", "string"),
            field("created_at", "int64"),
            field("inflight_expires_at", "int64"),
            optional(field("meta_data", "object"))));
    CONFIGS.put(
        SearchCollections.BALANCES,
        new Config(
            schema(SearchCollections.BALANCES, "created_at", true, balanceFields),
            "balance_id",
            List.of("created_at", "inflight_expires_at"),
            balanceInts));
    CONFIGS.put(
        SearchCollections.TRANSACTIONS,
        new Config(
            schema(
                SearchCollections.TRANSACTIONS,
                "created_at",
                true,
                List.of(
                    field("precise_amount", "string"),
                    sortCompanion("precise_amount"),
                    field("amount", "float"),
                    field("precision", "float"),
                    field("transaction_id", "string"),
                    field("parent_transaction", "string"),
                    reference(optional(field("source", "string")), "balances.id"),
                    reference(optional(field("destination", "string")), "balances.id"),
                    field("reference", "string"),
                    field("currency", "string"),
                    field("description", "string"),
                    field("status", "string"),
                    field("hash", "string"),
                    field("allow_overdraft", "bool"),
                    field("inflight", "bool"),
                    field("created_at", "int64"),
                    field("scheduled_for", "int64"),
                    field("inflight_expiry_date", "int64"),
                    field("effective_date", "int64"),
                    optional(field("meta_data", "object")),
                    optional(field("meta_data.QUEUED_PARENT_TRANSACTION", "string")))),
            "transaction_id",
            List.of("created_at", "scheduled_for", "inflight_expiry_date", "effective_date"),
            List.of("precise_amount")));
    CONFIGS.put(
        SearchCollections.RECONCILIATIONS,
        new Config(
            schema(
                SearchCollections.RECONCILIATIONS,
                "started_at",
                false,
                List.of(
                    field("reconciliation_id", "string"),
                    field("upload_id", "string"),
                    field("status", "string"),
                    field("matched_transactions", "int32"),
                    field("unmatched_transactions", "int32"),
                    field("started_at", "int64"),
                    field("completed_at", "int64"))),
            "reconciliation_id",
            List.of("started_at", "completed_at"),
            List.of()));
    List<Map<String, Object>> identityFields = new ArrayList<>();
    for (String f :
        List.of(
            "identity_id",
            "identity_type",
            "organization_name",
            "category",
            "first_name",
            "last_name",
            "other_names",
            "gender",
            "email_address",
            "phone_number",
            "nationality",
            "street",
            "country",
            "state",
            "post_code",
            "city")) {
      identityFields.add(field(f, "string"));
    }
    identityFields.add(field("dob", "int64"));
    identityFields.add(field("created_at", "int64"));
    identityFields.add(optional(field("meta_data", "object")));
    CONFIGS.put(
        SearchCollections.IDENTITIES,
        new Config(
            schema(SearchCollections.IDENTITIES, "created_at", true, identityFields),
            "identity_id",
            List.of("created_at", "dob"),
            List.of()));
  }

  private SearchSchemas() {}

  /** The schema to create {@code collection} with (a fresh mutable copy). */
  static Map<String, Object> schema(String collection) {
    return deepCopy(config(collection).schema());
  }

  /** The field holding the entity id. */
  static String idField(String collection) {
    return config(collection).idField();
  }

  /** Fields indexed as int64 epoch seconds. */
  static List<String> timeFields(String collection) {
    return config(collection).timeFields();
  }

  /** Big integers indexed as strings, each with a {@code _sort} companion. */
  static List<String> bigIntegerFields(String collection) {
    return config(collection).bigInts();
  }

  @SuppressWarnings("unchecked")
  static List<Map<String, Object>> fields(String collection) {
    return (List<Map<String, Object>>)
        java.util.Objects.requireNonNull(config(collection).schema().get("fields"));
  }

  /**
   * The {@code PATCH /collections} field changes that bring an existing collection with {@code
   * existing} fields up to date (Blnk {@code schemaMigrationFields}): missing fields are added, and
   * a big integer still typed int64 is dropped and re-added as a string in the same request.
   */
  static List<Map<String, Object>> migrationFields(
      String collection, List<Map<String, Object>> existing) {
    Map<String, Map<String, Object>> byName = new HashMap<>();
    for (Map<String, Object> f : existing) {
      byName.put(String.valueOf(f.get("name")), f);
    }
    List<Map<String, Object>> changes = new ArrayList<>();
    for (Map<String, Object> f : fields(collection)) {
      String name = String.valueOf(f.get("name"));
      Map<String, Object> old = byName.get(name);
      if (old == null) {
        changes.add(new LinkedHashMap<>(f));
      } else if ("int64".equals(old.get("type"))
          && "string".equals(f.get("type"))
          && bigIntegerFields(collection).contains(name)) {
        changes.add(Map.of("name", name, "drop", true));
        changes.add(new LinkedHashMap<>(f));
      }
    }
    return changes;
  }

  private static Config config(String collection) {
    Config c = CONFIGS.get(collection);
    if (c == null) {
      throw new IllegalArgumentException("unknown collection " + collection);
    }
    return c;
  }

  private static Map<String, Object> schema(
      String name, String sortBy, boolean nested, List<Map<String, Object>> fields) {
    List<Map<String, Object>> all = new ArrayList<>(fields);
    all.add(field(TenantFilter.FIELD, "string"));
    Map<String, Object> schema = new LinkedHashMap<>();
    schema.put("name", name);
    schema.put("fields", List.copyOf(all));
    schema.put("default_sorting_field", sortBy);
    if (nested) {
      schema.put("enable_nested_fields", true);
    }
    return schema;
  }

  private static Map<String, Object> field(String name, String type) {
    Map<String, Object> f = new LinkedHashMap<>();
    f.put("name", name);
    f.put("type", type);
    f.put("facet", true);
    return f;
  }

  private static Map<String, Object> sortCompanion(String bigInt) {
    Map<String, Object> f = new LinkedHashMap<>();
    f.put("name", bigInt + SORT_SUFFIX);
    f.put("type", "int64");
    f.put("optional", true);
    f.put("sort", true);
    return f;
  }

  private static Map<String, Object> optional(Map<String, Object> f) {
    f.put("optional", true);
    return f;
  }

  private static Map<String, Object> reference(Map<String, Object> f, String target) {
    f.put("reference", target);
    f.put("async_reference", true);
    return f;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> deepCopy(Map<String, Object> schema) {
    Map<String, Object> copy = new LinkedHashMap<>(schema);
    List<Map<String, Object>> fields = new ArrayList<>();
    for (Map<String, Object> f :
        (List<Map<String, Object>>) java.util.Objects.requireNonNull(schema.get("fields"))) {
      fields.add(new LinkedHashMap<>(f));
    }
    copy.put("fields", fields);
    return copy;
  }
}
