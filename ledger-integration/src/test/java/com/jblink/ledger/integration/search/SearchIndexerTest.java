package com.jblink.ledger.integration.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.model.IndexTask;
import com.jblink.ledger.service.model.IndexTask.DocumentRef;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Port of Jblink {@code index_task_test.go} and {@code index_batch_ordering_test.go}: every
 * document is re-read from Postgres (here: a map standing in for it) under the task's tenant at
 * index time, a transaction's balances are imported before it, and Typesense backpressure is
 * reported apart from ordinary failures.
 */
class SearchIndexerTest {

  /** The "database": tenant -> collection:id -> current row. */
  final Map<String, Map<String, Map<String, Object>>> rows = new HashMap<>();

  final List<String> imports = new ArrayList<>();
  DocumentImporter importer =
      (collection, docs) -> {
        docs.forEach(d -> imports.add(collection + "/" + d.get("id") + "@" + d.get("stamp")));
        return docs.stream().map(d -> Map.<String, Object>of("success", true)).toList();
      };

  final List<String> deletions = new ArrayList<>();
  DocumentDeleter deleter =
      (collection, id, tenant) -> deletions.add(collection + "/" + id + "@" + tenant);

  SearchIndexer indexer() {
    return new SearchIndexer(
        List.of(source("ledgers"), source("balances"), source("transactions")),
        (collection, docs) -> importer.importUpsert(collection, docs),
        (collection, id, tenant) -> deleter.deleteForTenant(collection, id, tenant));
  }

  SearchDocumentSource source(String collection) {
    return new SearchDocumentSource() {
      @Override
      public String collection() {
        return collection;
      }

      @Override
      public List<Map<String, Object>> load(String id, boolean refresh) {
        String tenant = TenantContext.require();
        Map<String, Object> row = rows.getOrDefault(tenant, Map.of()).get(collection + ":" + id);
        return row == null ? List.of() : List.of(row);
      }
    };
  }

  void row(String tenant, String collection, String id, String stamp) {
    rows.computeIfAbsent(tenant, t -> new HashMap<>())
        .put(collection + ":" + id, Map.of("id", id, "stamp", stamp, "tenant_id", tenant));
  }

  static IndexTask task(String tenant, String collection, String id, DocumentRef... deps) {
    return new IndexTask(tenant, collection, id, IndexTask.Mode.UPSERT, List.of(deps), 0);
  }

  static IndexTask refresh(String tenant, String collection, String id) {
    return new IndexTask(tenant, collection, id, IndexTask.Mode.REFRESH, List.of(), 0);
  }

  @Test
  void testProcessIndexRefresh_LedgerUsesLatestDatabaseStateRegardlessOfTaskOrder() {
    row("tnt_a", "ledgers", "ldg_1", "newest");
    SearchIndexer.Result result =
        indexer()
            .index(
                List.of(refresh("tnt_a", "ledgers", "ldg_1"), task("tnt_a", "ledgers", "ldg_1")));
    assertThat(result.backpressure()).isFalse();
    assertThat(result.failed()).isEmpty();
    assertThat(imports).containsExactly("ledgers/ldg_1@newest");
  }

  @Test
  void testProcessIndexBatch_PrimaryTransactionRereadsPostgres() {
    row("tnt_a", "balances", "bln_s", "b1");
    row("tnt_a", "balances", "bln_d", "b1");
    row("tnt_a", "transactions", "txn_1", "stamped-after-commit");
    indexer()
        .index(
            List.of(
                task(
                    "tnt_a",
                    "transactions",
                    "txn_1",
                    new DocumentRef("balances", "bln_s"),
                    new DocumentRef("balances", "bln_d"))));
    assertThat(imports)
        .containsExactly(
            "balances/bln_s@b1", "balances/bln_d@b1", "transactions/txn_1@stamped-after-commit");
  }

  @Test
  void balancesOfTheWholeBatchAreImportedBeforeAnyTransaction() {
    row("tnt_a", "balances", "bln_s", "b");
    row("tnt_a", "transactions", "txn_1", "t");
    row("tnt_a", "transactions", "txn_2", "t");
    indexer()
        .index(
            List.of(
                task("tnt_a", "transactions", "txn_1"),
                task("tnt_a", "transactions", "txn_2", new DocumentRef("balances", "bln_s"))));
    assertThat(imports)
        .containsExactly("balances/bln_s@b", "transactions/txn_1@t", "transactions/txn_2@t");
  }

  @Test
  void eachTaskIsReReadUnderItsOwnTenant() {
    row("tnt_a", "ledgers", "ldg_a", "a");
    row("tnt_b", "ledgers", "ldg_b", "b");
    indexer()
        .index(
            List.of(
                task("tnt_a", "ledgers", "ldg_a"),
                task("tnt_b", "ledgers", "ldg_a"),
                task("tnt_b", "ledgers", "ldg_b")));
    assertThat(imports).containsExactly("ledgers/ldg_a@a", "ledgers/ldg_b@b");
  }

  @Test
  void aDocumentThatIsGoneIsRemovedFromItsTenantsIndexAndTheTaskCompletes() {
    SearchIndexer.Result result = indexer().index(List.of(task("tnt_a", "ledgers", "ldg_x")));
    assertThat(result.failed()).isEmpty();
    assertThat(imports).isEmpty();
    assertThat(deletions).containsExactly("ledgers/ldg_x@tnt_a");
  }

  @Test
  void aGoneDependencyIsNotDeleted() {
    row("tnt_a", "transactions", "txn_1", "t");
    indexer()
        .index(
            List.of(task("tnt_a", "transactions", "txn_1", new DocumentRef("balances", "bln_x"))));
    assertThat(deletions).isEmpty();
  }

  @Test
  void aFailedDeletionUnderBackpressureIsRetriedLater() {
    deleter =
        (collection, id, tenant) -> {
          throw new TypesenseException(503, "busy");
        };
    assertThat(indexer().index(List.of(task("tnt_a", "ledgers", "ldg_x"))).backpressure()).isTrue();
  }

  @Test
  void aCollectionWithNoSourceYetCompletesWithoutIndexing() {
    SearchIndexer.Result result =
        indexer().index(List.of(task("tnt_a", "reconciliations", "rec_1")));
    assertThat(deletions).isEmpty();
    assertThat(result.failed()).isEmpty();
    assertThat(result.backpressure()).isFalse();
  }

  @Test
  void aRejectedDocumentFailsOnlyTheTasksThatNeedIt() {
    row("tnt_a", "ledgers", "ldg_1", "x");
    row("tnt_a", "ledgers", "ldg_2", "x");
    importer =
        (collection, docs) ->
            docs.stream()
                .map(d ->
                    d.get("id").equals("ldg_2")
                        ? Map.<String, Object>of("success", false, "error", "bad field")
                        : Map.<String, Object>of("success", true))
                .toList();
    SearchIndexer.Result result =
        indexer()
            .index(List.of(task("tnt_a", "ledgers", "ldg_1"), task("tnt_a", "ledgers", "ldg_2")));
    assertThat(result.backpressure()).isFalse();
    assertThat(result.failed()).containsOnlyKeys(1);
  }

  @Test
  void aServiceUnavailableAnswerIsBackpressure() {
    row("tnt_a", "ledgers", "ldg_1", "x");
    importer =
        (collection, docs) -> {
          throw new TypesenseException(503, "Not Ready or Lagging");
        };
    SearchIndexer.Result result = indexer().index(List.of(task("tnt_a", "ledgers", "ldg_1")));
    assertThat(result.backpressure()).isTrue();
  }

  @Test
  void anOutOfMemoryImportLineIsBackpressure() {
    row("tnt_a", "ledgers", "ldg_1", "x");
    importer =
        (collection, docs) ->
            List.of(
                Map.of("success", false, "error", "Rejecting write: OUT_OF_MEMORY", "code", 422));
    assertThat(indexer().index(List.of(task("tnt_a", "ledgers", "ldg_1"))).backpressure()).isTrue();
  }

  @Test
  void anOrdinaryTypesenseErrorFailsTheTasksOfThatCollection() {
    row("tnt_a", "ledgers", "ldg_1", "x");
    importer =
        (collection, docs) -> {
          throw new TypesenseException(400, "Bad JSON.");
        };
    SearchIndexer.Result result = indexer().index(List.of(task("tnt_a", "ledgers", "ldg_1")));
    assertThat(result.backpressure()).isFalse();
    assertThat(result.failed()).containsOnlyKeys(0);
  }
}
