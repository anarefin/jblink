package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.ForbiddenException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.SearchService;
import com.jblink.ledger.service.domain.Scopes;
import com.jblink.ledger.service.domain.SearchCollections;
import com.jblink.ledger.service.model.Caller;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /search/{collection}} and {@code POST /multi-search} (05 §10), a port of Jblink
 * {@code api/search.go}. Both need {@code search:read} (07 §5) plus the read scope of each
 * collection searched, and pass Typesense's response through: 201 for a search (as Jblink answers),
 * 200 for a multi-search. A body that is not a JSON object is {@code SRCH_QUERY_INVALID}. With
 * search disabled both answer 503 {@code SRCH_FAILED} (08 §4).
 */
@RestController
public class SearchController {

  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  private final SearchService search;
  private final JsonMapper json;

  public SearchController(SearchService search, JsonMapper json) {
    this.search = search;
    this.json = json;
  }

  @ApiResponse(responseCode = "201", description = "Typesense search result (Jblink answers 201)")
  @PostMapping("/search/{collection}")
  public ResponseEntity<Object> search(
      @PathVariable String collection,
      @RequestBody(required = false) @Nullable String body,
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller) {
    return run(
        HttpStatus.CREATED,
        body,
        params -> {
          authorize(caller, collection);
          return search.search(collection, params);
        });
  }

  @PostMapping("/multi-search")
  public ResponseEntity<Object> multiSearch(
      @RequestBody(required = false) @Nullable String body,
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller) {
    return run(
        HttpStatus.OK,
        body,
        params -> {
          if (params.get("searches") instanceof List<?> searches) {
            for (Object s : searches) {
              if (s instanceof Map<?, ?> m && m.get("collection") instanceof String c) {
                authorize(caller, c);
              }
            }
          }
          return search.multiSearch(params);
        });
  }

  /**
   * 07 §5: besides {@code search:read} (checked by the scope matrix), an API key needs the read
   * scope of each collection it searches, so a search-only key cannot read identities' personal
   * data. {@code :write} also passes, as on the {@code /filter} read queries.
   */
  private static void authorize(@Nullable Caller caller, String collection) {
    if (!(caller instanceof Caller.ApiKey key)) {
      return;
    }
    SearchCollections.scopeResource(collection)
        .ifPresent(resource -> {
          if (!Scopes.permits(key.scopes(), resource, Scopes.READ)
              && !Scopes.permits(key.scopes(), resource, Scopes.WRITE)) {
            throw new ForbiddenException(
                ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
                "Insufficient permissions for " + resource + ":" + Scopes.READ);
          }
        });
  }

  private ResponseEntity<Object> run(
      HttpStatus status, @Nullable String body, Function<Map<String, Object>, String> query) {
    if (!search.enabled()) {
      // 08 §4 asks for 503 here, while SRCH_FAILED's catalogue status (06 §3) is 500.
      return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
          .contentType(MediaType.APPLICATION_JSON)
          .body(ErrorEnvelope.standard(ErrorCode.SRCH_FAILED, "search is not enabled", null));
    }
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_JSON)
        .body(query.apply(parse(body)));
  }

  private Map<String, Object> parse(@Nullable String body) {
    if (body == null || body.isBlank()) {
      throw new ValidationException(ErrorCode.SRCH_QUERY_INVALID, "invalid request body");
    }
    try {
      Map<String, Object> parsed = json.readValue(body, MAP);
      if (parsed == null) {
        throw new ValidationException(ErrorCode.SRCH_QUERY_INVALID, "invalid request body");
      }
      return parsed;
    } catch (JacksonException e) {
      throw new ValidationException(ErrorCode.SRCH_QUERY_INVALID, "invalid request body");
    }
  }
}
