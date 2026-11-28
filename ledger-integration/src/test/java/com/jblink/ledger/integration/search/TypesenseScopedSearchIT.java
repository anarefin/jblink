package com.jblink.ledger.integration.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.TypesenseTestContainer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Against a real Typesense 30.2: the start-up migration creates every collection and is idempotent,
 * documents import with {@code action=upsert}, and the scoped search key alone (07 §3) confines a
 * search to its tenant even when the request's own {@code filter_by} names another tenant.
 */
class TypesenseScopedSearchIT {

  static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void theScopedKeyAloneConfinesASearchToItsTenant() {
    TypesenseClient client =
        new TypesenseClient(
            TypesenseTestContainer.url(), TypesenseTestContainer.API_KEY, Duration.ofSeconds(5));
    LedgerContainers.startAndMigrate();
    Config config = new Config();
    config.useSingleServer().setAddress(LedgerContainers.redisUrl());
    RedissonClient redisson = Redisson.create(config);
    try {
      SearchSchemaBootstrap bootstrap =
          new SearchSchemaBootstrap(client, redisson, IndexWorkerIT.properties());
      bootstrap.migrate();
      bootstrap.migrate();
      for (String c : SearchSchemas.CREATION_ORDER) {
        assertThat(client.retrieveCollection(c)).isPresent();
      }
    } finally {
      redisson.shutdown();
    }

    String name = "scoped-" + UUID.randomUUID();
    Instant now = Instant.now();
    List<Map<String, Object>> results =
        client.importUpsert(
            "ledgers",
            List.of(
                SearchDocuments.ledger(new Ledger("ldg_a_" + name, name, now, Map.of()), "tnt_a"),
                SearchDocuments.ledger(new Ledger("ldg_b_" + name, name, now, Map.of()), "tnt_b"),
                SearchDocuments.ledger(
                    new Ledger("general_ledger_id", "General Ledger", now, Map.of()), "tnt_a"),
                SearchDocuments.ledger(
                    new Ledger("general_ledger_id", "General Ledger", now, Map.of()), "tnt_b")));
    assertThat(results).allSatisfy(r -> assertThat(r).containsEntry("success", true));

    String parent = ScopedSearchKeys.searchKeyValue(TypesenseTestContainer.API_KEY);
    client.ensureSearchKey(parent);
    client.ensureSearchKey(parent);
    String bKey = ScopedSearchKeys.forTenant(parent, "tnt_b");

    assertThat(ids(client.search("ledgers", Map.of("q", name, "query_by", "name"), bKey)))
        .containsExactly("ldg_b_" + name);
    assertThat(
            ids(
                client.search(
                    "ledgers",
                    Map.of("q", name, "query_by", "name", "filter_by", "tenant_id:=`tnt_a`"),
                    bKey)))
        .isEmpty();
    assertThat(
            ids(
                client.search(
                    "ledgers",
                    Map.of("q", "*", "filter_by", "ledger_id:=general_ledger_id"),
                    bKey)))
        .containsExactly("general_ledger_id:tnt_b");
    // A pinned (curated) hit skips filter_by unless filter_curated_hits is on; the key embeds it,
    // so even a request that turns it off cannot pin tenant A's document.
    assertThat(
            ids(
                client.search(
                    "ledgers",
                    Map.of(
                        "q",
                        name,
                        "query_by",
                        "name",
                        "pinned_hits",
                        "ldg_a_" + name + ":1",
                        "filter_curated_hits",
                        "false"),
                    bKey)))
        .doesNotContain("ldg_a_" + name)
        .containsExactly("ldg_b_" + name);
  }

  private static List<String> ids(String response) {
    Map<String, Object> body = JSON.readValue(response, new TypeReference<>() {});
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> hits = (List<Map<String, Object>>) body.get("hits");
    return hits.stream()
        .map(h -> String.valueOf(((Map<?, ?>) h.get("document")).get("id")))
        .toList();
  }
}
