package com.jblink.ledger.integration.search;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.SearchService;
import com.jblink.ledger.service.domain.SearchCollections;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link SearchService} over Typesense (05 §10, 07 §3). Each query is bound to the caller's tenant
 * twice: its {@code filter_by} becomes {@code tenant_id:=`<tenant>` && (<client filter>)} ({@link
 * TenantFilter}), and it is sent with a scoped search key embedding {@code tenant_id:=`<tenant>`},
 * which Typesense ANDs with any filter the request carries. Only {@link #ALLOWED} parameters are
 * accepted, and none may contain a {@code $} join: a {@code preset}, an API-key parameter or a join
 * is {@code SRCH_QUERY_INVALID}. Typesense's answer is passed through as it came.
 */
public class TypesenseSearchService implements SearchService {

  private static final Logger log = LoggerFactory.getLogger(TypesenseSearchService.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
  static final String FILTER_BY = "filter_by";
  static final String GENERATED_BY_STAMP = "meta_data";
  static final String COLLECTION = "collection";

  /** Curated (pinned) hits skip filter_by unless this is on, so it is always on (07 §3). */
  static final String FILTER_CURATED_HITS = "filter_curated_hits";

  /** Typesense search parameters a client may send (05 §10); {@code collection} in multi-search. */
  static final Set<String> ALLOWED =
      Set.of(
          COLLECTION,
          "q",
          "query_by",
          "query_by_weights",
          "text_match_type",
          "prefix",
          "infix",
          "filter_by",
          "sort_by",
          "facet_by",
          "facet_query",
          "max_facet_values",
          "facet_strategy",
          "facet_return_parent",
          "facet_sample_percent",
          "facet_sample_threshold",
          "page",
          "per_page",
          "offset",
          "limit",
          "group_by",
          "group_limit",
          "group_missing_values",
          "include_fields",
          "exclude_fields",
          "highlight_fields",
          "highlight_full_fields",
          "highlight_affix_num_tokens",
          "highlight_start_tag",
          "highlight_end_tag",
          "enable_highlight_v1",
          "snippet_threshold",
          "num_typos",
          "min_len_1typo",
          "min_len_2typo",
          "split_join_tokens",
          "typo_tokens_threshold",
          "drop_tokens_threshold",
          "drop_tokens_mode",
          "enable_typos_for_numerical_tokens",
          "enable_typos_for_alpha_numerical_tokens",
          "prioritize_exact_match",
          "prioritize_token_position",
          "prioritize_num_matching_fields",
          "exhaustive_search",
          "search_cutoff_ms",
          "max_candidates",
          "use_cache",
          "cache_ttl");

  private final @Nullable TypesenseClient client;
  private final String parentKey;
  private volatile boolean keyEnsured;

  /** {@code client} is {@code null} when search is disabled. */
  public TypesenseSearchService(@Nullable TypesenseClient client, String adminKey) {
    this.client = client;
    this.parentKey = ScopedSearchKeys.searchKeyValue(adminKey);
  }

  @Override
  public boolean enabled() {
    return client != null;
  }

  @Override
  public String search(String collection, Map<String, Object> parameters) {
    TypesenseClient c = requireClient();
    requireKnown(collection);
    String tenant = TenantContext.require();
    Map<String, String> query = new LinkedHashMap<>();
    parameters.forEach((k, v) -> {
      // meta_data is the API-11 stamp on every POST body; Jblink's binding drops it too.
      if (!GENERATED_BY_STAMP.equals(k)) {
        query.put(allowed(k), noJoin(k, scalar(k, v)));
      }
    });
    query.put(FILTER_BY, TenantFilter.combine(tenant, query.get(FILTER_BY)));
    query.put(FILTER_CURATED_HITS, "true");
    return call(() -> c.search(collection, query, ScopedSearchKeys.forTenant(parentKey, tenant)));
  }

  @Override
  public String multiSearch(Map<String, Object> body) {
    TypesenseClient c = requireClient();
    String tenant = TenantContext.require();
    if (!(body.get("searches") instanceof List<?> searches) || searches.isEmpty()) {
      throw invalid("searches must be a non-empty list");
    }
    List<Map<String, Object>> scoped = new ArrayList<>();
    for (Object s : searches) {
      if (!(s instanceof Map<?, ?> search)) {
        throw invalid("each search must be an object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      search.forEach((k, v) -> {
        String key = String.valueOf(k);
        if (!GENERATED_BY_STAMP.equals(key)) {
          copy.put(allowed(key), COLLECTION.equals(key) ? v : noJoin(key, scalar(key, v)));
        }
      });
      Object collection = copy.get("collection");
      if (!(collection instanceof String name)) {
        throw invalid("each search must name its collection");
      }
      requireKnown(name);
      Object filter = copy.get(FILTER_BY);
      if (filter != null && !(filter instanceof String)) {
        throw invalid("filter_by must be a string");
      }
      copy.put(FILTER_BY, TenantFilter.combine(tenant, (String) filter));
      copy.put(FILTER_CURATED_HITS, true);
      scoped.add(copy);
    }
    return call(() ->
        c.multiSearch(Map.of("searches", scoped), ScopedSearchKeys.forTenant(parentKey, tenant)));
  }

  private interface Call {
    String run();
  }

  private String call(Call call) {
    TypesenseClient c = requireClient();
    if (!keyEnsured) {
      ensureKey(c);
    }
    try {
      return call.run();
    } catch (TypesenseException e) {
      if (e.status() == 401 || e.status() == 403) {
        // The search key may not exist yet (another instance, or Typesense was reset).
        ensureKey(c);
        try {
          return call.run();
        } catch (TypesenseException retry) {
          throw translate(retry);
        }
      }
      throw translate(e);
    }
  }

  private void ensureKey(TypesenseClient c) {
    try {
      c.ensureSearchKey(parentKey);
      keyEnsured = true;
    } catch (TypesenseException e) {
      log.warn("could not ensure the typesense search key: {}", e.getMessage());
    }
  }

  private static RuntimeException translate(TypesenseException e) {
    String message = message(e.body());
    // Typesense answers 404 both for a missing collection (not migrated yet: a failure) and for a
    // field the parameters name that the schema lacks (an invalid query).
    boolean missingCollection =
        e.status() == 404
            && (message == null || message.toLowerCase(Locale.ROOT).startsWith("not found"));
    if (e.status() == 400 || e.status() == 422 || (e.status() == 404 && !missingCollection)) {
      return invalid(message == null ? "invalid search parameters" : message);
    }
    return new InternalErrorException(ErrorCode.SRCH_FAILED, "search failed", null, e);
  }

  private static @Nullable String message(String body) {
    try {
      Object m = JSON.readValue(body, MAP).get("message");
      return m == null ? null : m.toString();
    } catch (RuntimeException notJson) {
      return null;
    }
  }

  private TypesenseClient requireClient() {
    if (client == null) {
      throw new InternalErrorException(ErrorCode.SRCH_FAILED, "search is not enabled");
    }
    return client;
  }

  private static void requireKnown(String collection) {
    if (!SearchCollections.isKnown(collection)) {
      throw invalid("unknown collection: " + collection);
    }
  }

  /**
   * {@code name} if it is an allowlisted search parameter. Everything else is refused: notably
   * {@code preset} (server-stored parameters the request cannot see), {@code x-typesense-api-key}
   * and anything added to Typesense later.
   */
  private static String allowed(String name) {
    if (!ALLOWED.contains(name)) {
      throw invalid("search parameter not allowed: " + name);
    }
    return name;
  }

  /** A {@code $collection(...)} join reads another collection without the tenant filter. */
  private static String noJoin(String name, String value) {
    if (value.indexOf('$') >= 0) {
      throw invalid(name + " must not join collections ($)");
    }
    return value;
  }

  private static String scalar(String name, @Nullable Object value) {
    return switch (value) {
      case String s -> s;
      case BigDecimal d -> d.toPlainString();
      case Number n -> n.toString();
      case Boolean b -> b.toString();
      case null, default -> throw invalid(name + " must be a string, number or boolean");
    };
  }

  private static ValidationException invalid(String message) {
    return new ValidationException(ErrorCode.SRCH_QUERY_INVALID, message);
  }
}
