package com.jblink.ledger.integration.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 05 §10, 07 §3: only allowlisted Typesense search parameters reach Typesense; a {@code $} join
 * (which could read another collection's documents) and a {@code preset} (server-stored parameters
 * the request cannot see) are refused, and the tenant filter is always applied.
 */
class TypesenseSearchServiceTest {

  final List<Map<String, Object>> sent = new ArrayList<>();

  final TypesenseClient client =
      new TypesenseClient("http://unused", "admin", Duration.ofSeconds(1)) {
        @Override
        public String search(String collection, Map<String, String> parameters, String apiKey) {
          sent.add(new java.util.HashMap<>(parameters));
          return "{}";
        }

        @Override
        public String multiSearch(Map<String, Object> body, String apiKey) {
          sent.add(body);
          return "{}";
        }

        @Override
        public void ensureSearchKey(String value) {}
      };

  final TypesenseSearchService service = new TypesenseSearchService(client, "admin");

  String search(Map<String, Object> params) {
    return TenantContext.callAs("tnt_b", () -> service.search("balances", params));
  }

  String multi(Map<String, Object> search) {
    return TenantContext.callAs(
        "tnt_b", () -> service.multiSearch(Map.of("searches", List.of(search))));
  }

  static void refused(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.SRCH_QUERY_INVALID));
  }

  @Test
  void allowlistedParametersPassWithTheTenantFilter() {
    search(Map.of("q", "x", "query_by", "currency", "per_page", 10, "sort_by", "created_at:desc"));
    assertThat(sent.getFirst())
        .containsEntry("q", "x")
        .containsEntry("per_page", "10")
        .containsEntry("filter_by", "tenant_id:=`tnt_b`")
        .containsEntry("filter_curated_hits", "true");
  }

  // Typesense applies filter_by to pinned (curated) hits only with filter_curated_hits=true, so a
  // pinned id of another tenant's document would otherwise be returned.
  @Test
  void curationParametersAreRefusedAndCuratedHitsAreAlwaysFiltered() {
    for (String p :
        List.of("pinned_hits", "hidden_hits", "enable_overrides", "filter_curated_hits")) {
      refused(() -> search(Map.of("q", "*", p, "bln_a:1")));
      refused(() -> multi(Map.of("collection", "balances", "q", "*", p, "false")));
    }
    assertThat(sent).isEmpty();
    multi(Map.of("collection", "balances", "q", "*"));
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> searches =
        (List<Map<String, Object>>) sent.getFirst().get("searches");
    assertThat(searches.getFirst()).containsEntry("filter_curated_hits", true);
  }

  @Test
  void theApiElevenMetadataStampIsDropped() {
    search(Map.of("q", "*", "meta_data", Map.of("JBLINK_GENERATED_BY", "api_key_1")));
    assertThat(sent.getFirst()).doesNotContainKey("meta_data");
  }

  @Test
  void joinsAreRefusedInEveryParameter() {
    refused(() -> search(Map.of("q", "*", "include_fields", "$identities(*)")));
    refused(() -> search(Map.of("q", "*", "filter_by", "$identities(tenant_id:=tnt_a)")));
    refused(() -> search(Map.of("q", "*", "sort_by", "$ledgers(created_at:desc)")));
    refused(
        () -> multi(Map.of("collection", "balances", "q", "*", "include_fields", "$ledgers(*)")));
    assertThat(sent).isEmpty();
  }

  @Test
  void presetsAndUnknownParametersAreRefused() {
    refused(() -> search(Map.of("q", "*", "preset", "other_tenant")));
    refused(() -> search(Map.of("q", "*", "x-typesense-api-key", "admin")));
    refused(() -> search(Map.of("q", "*", "stopwords", "set")));
    refused(() -> multi(Map.of("collection", "balances", "q", "*", "preset", "p")));
    refused(() -> multi(Map.of("collection", "balances", "q", "*", "x-typesense-api-key", "k")));
    assertThat(sent).isEmpty();
  }
}
