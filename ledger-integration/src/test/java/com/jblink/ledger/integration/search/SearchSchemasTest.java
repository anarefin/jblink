package com.jblink.ledger.integration.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.domain.SearchCollections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Port of Jblink {@code internal/search/search_test.go} schema scenarios, plus tenancy (07 §3). */
class SearchSchemasTest {

  @Test
  void testTransactionSchemaHasEffectiveDate() {
    assertThat(field(SearchCollections.TRANSACTIONS, "effective_date"))
        .containsEntry("type", "int64")
        .containsEntry("facet", true);
  }

  @Test
  void testTransactionSchemaHasQueuedParentTransaction() {
    assertThat(field(SearchCollections.TRANSACTIONS, "meta_data.QUEUED_PARENT_TRANSACTION"))
        .containsEntry("type", "string")
        .containsEntry("optional", true);
  }

  @Test
  void testTransactionSchemaDefaultSortField() {
    assertThat(SearchSchemas.schema(SearchCollections.TRANSACTIONS))
        .containsEntry("default_sorting_field", "created_at");
  }

  @Test
  void testTransactionSchemaTimeFieldsComplete() {
    assertThat(SearchSchemas.timeFields(SearchCollections.TRANSACTIONS))
        .containsExactlyInAnyOrder(
            "created_at", "scheduled_for", "inflight_expiry_date", "effective_date");
    for (String f : SearchSchemas.timeFields(SearchCollections.TRANSACTIONS)) {
      assertThat(field(SearchCollections.TRANSACTIONS, f)).containsEntry("type", "int64");
    }
  }

  @Test
  void testAllSchemas() {
    for (String collection : SearchCollections.ALL) {
      Map<String, Object> schema = SearchSchemas.schema(collection);
      assertThat(schema).containsEntry("name", collection);
      assertThat(fields(collection)).isNotEmpty();
      assertThat(field(collection, "tenant_id"))
          .containsEntry("type", "string")
          .containsEntry("facet", true);
      assertThat(field(collection, SearchSchemas.idField(collection)))
          .containsEntry("type", "string");
    }
  }

  @Test
  void bigIntegersAreStringsWithAnInt64SortCompanion() {
    for (String f :
        List.of(
            "balance",
            "credit_balance",
            "debit_balance",
            "inflight_balance",
            "inflight_credit_balance",
            "inflight_debit_balance")) {
      assertThat(field(SearchCollections.BALANCES, f)).containsEntry("type", "string");
      assertThat(field(SearchCollections.BALANCES, f + SearchSchemas.SORT_SUFFIX))
          .containsEntry("type", "int64")
          .containsEntry("optional", true)
          .containsEntry("sort", true);
    }
    assertThat(field(SearchCollections.TRANSACTIONS, "precise_amount"))
        .containsEntry("type", "string");
    assertThat(field(SearchCollections.TRANSACTIONS, "precise_amount_sort"))
        .containsEntry("type", "int64");
  }

  @Test
  void createdAtIsAnInt64Epoch() {
    for (String collection : SearchCollections.ALL) {
      if (!collection.equals(SearchCollections.RECONCILIATIONS)) {
        assertThat(field(collection, "created_at")).containsEntry("type", "int64");
      }
    }
  }

  @Test
  void noSharedCollectionReferencesAnother() {
    // A reference would let a $collection(...) join read documents of any tenant (07 §3).
    for (String collection : SearchCollections.ALL) {
      assertThat(fields(collection))
          .as(collection)
          .allSatisfy(f -> assertThat(f).doesNotContainKeys("reference", "async_reference"));
    }
  }

  @Test
  void referencedCollectionsAreCreatedFirst() {
    List<String> order = SearchSchemas.CREATION_ORDER;
    assertThat(order).containsExactlyInAnyOrderElementsOf(SearchCollections.ALL);
    assertThat(order.indexOf("identities")).isLessThan(order.indexOf("balances"));
    assertThat(order.indexOf("balances")).isLessThan(order.indexOf("transactions"));
  }

  @Test
  void migrationAddsMissingFieldsAndRetypesInt64BigIntegers() {
    List<Map<String, Object>> existing =
        List.of(
            Map.of("name", "balance", "type", "int64"),
            Map.of("name", "balance_id", "type", "string"));
    List<Map<String, Object>> changes =
        SearchSchemas.migrationFields(SearchCollections.BALANCES, existing);
    assertThat(changes).contains(Map.of("name", "balance", "drop", true));
    assertThat(changes.stream().map(c -> c.get("name")))
        .contains("tenant_id", "credit_balance", "balance")
        .doesNotContain("balance_id");
    assertThat(SearchSchemas.migrationFields(SearchCollections.LEDGERS, fields("ledgers")))
        .isEmpty();
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> fields(String collection) {
    return (List<Map<String, Object>>) SearchSchemas.schema(collection).get("fields");
  }

  private static Map<String, Object> field(String collection, String name) {
    return fields(collection).stream()
        .filter(f -> name.equals(f.get("name")))
        .findFirst()
        .orElseThrow(() -> new AssertionError(collection + " has no field " + name));
  }
}
