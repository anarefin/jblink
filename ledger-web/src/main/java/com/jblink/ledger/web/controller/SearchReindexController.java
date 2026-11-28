package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.SearchReindexService;
import com.jblink.ledger.service.model.ReindexProgress;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /search/reindex} and {@code GET /search/reindex} (05 §10, 08 §4), a port of Blnk
 * {@code api/reindex.go}. A tenant caller reindexes and watches its own tenant; the platform admin,
 * who has no tenant (07 §1), the all-tenants scope. A start answers 202 {@code {message,
 * progress}}, or 409 {@code SRCH_REINDEX_IN_PROGRESS} with the running job's {@code progress}; the
 * progress is 200, or 404 {@code SRCH_REINDEX_NOT_STARTED}. With search disabled both are 503
 * {@code SRCH_FAILED}.
 */
@RestController
public class SearchReindexController {

  static final String STARTED = "Reindex operation started";
  static final String IN_PROGRESS = "A reindex operation is already in progress";
  static final String NOT_STARTED = "No reindex operation has been started";

  /** {@code LedgerAuthentication.ROLE_PLATFORM_ADMIN} (the security module's constant). */
  static final String PLATFORM_ADMIN = "ROLE_PLATFORM_ADMIN";

  private final SearchReindexService reindex;
  private final JsonMapper json;

  public SearchReindexController(SearchReindexService reindex, JsonMapper json) {
    this.reindex = reindex;
    this.json = json;
  }

  @ApiResponse(responseCode = "202", description = "Reindex started, with its progress")
  @PostMapping("/search/reindex")
  public ResponseEntity<Object> start(@RequestBody(required = false) @Nullable String body) {
    if (!reindex.enabled()) {
      return disabled();
    }
    SearchReindexService.Start start = reindex.start(scope(), batchSize(body));
    Map<String, Object> answer = new LinkedHashMap<>();
    if (start.started()) {
      answer.put("message", STARTED);
      answer.put("progress", start.progress());
      return json(HttpStatus.ACCEPTED, answer);
    }
    answer.putAll(
        ErrorEnvelope.standard(ErrorCode.SRCH_REINDEX_IN_PROGRESS, IN_PROGRESS, start.progress()));
    answer.put("progress", start.progress());
    return json(HttpStatus.CONFLICT, answer);
  }

  @GetMapping("/search/reindex")
  public ResponseEntity<Object> progress() {
    if (!reindex.enabled()) {
      return disabled();
    }
    ReindexProgress progress =
        reindex
            .progress(scope())
            .orElseThrow(
                () -> new NotFoundException(ErrorCode.SRCH_REINDEX_NOT_STARTED, NOT_STARTED));
    return json(HttpStatus.OK, progress);
  }

  /**
   * The caller's tenant, or {@code null} (every tenant) for the platform admin. Anyone else without
   * a tenant is refused, so the all-tenants scope is never reached by accident.
   */
  private static @Nullable String scope() {
    Optional<String> tenant = TenantContext.current();
    if (tenant.isPresent()) {
      return tenant.get();
    }
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    boolean admin =
        auth != null
            && auth.getAuthorities().stream()
                .anyMatch(a -> PLATFORM_ADMIN.equals(a.getAuthority()));
    if (!admin) {
      throw new UnauthorizedException(
          ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant could be resolved for this request");
    }
    return null;
  }

  /**
   * {@code batch_size}, or 0 (the default) when the body or the field is absent. 05 §10 gives no
   * range, so it is an integer from 1 to {@value SearchReindexService#MAX_BATCH_SIZE} (the default
   * is also the cap); anything else, or a body that is not a JSON object, is {@code
   * GEN_VALIDATION_ERROR}.
   */
  private int batchSize(@Nullable String body) {
    if (body == null || body.isBlank()) {
      return 0;
    }
    JsonNode root;
    try {
      root = json.readTree(body);
    } catch (JacksonException e) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, "invalid request body");
    }
    if (root == null || !root.isObject()) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, "invalid request body");
    }
    JsonNode size = root.get("batch_size");
    if (size == null) {
      return 0;
    }
    if (!size.isIntegralNumber()
        || !size.canConvertToInt()
        || size.intValue() < 1
        || size.intValue() > SearchReindexService.MAX_BATCH_SIZE) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR,
          "batch_size must be an integer between 1 and " + SearchReindexService.MAX_BATCH_SIZE);
    }
    return size.intValue();
  }

  private static ResponseEntity<Object> disabled() {
    // 08 §4 asks for 503 here, while SRCH_FAILED's catalogue status (06 §3) is 500.
    return json(
        HttpStatus.SERVICE_UNAVAILABLE,
        ErrorEnvelope.standard(ErrorCode.SRCH_FAILED, "search is not enabled", null));
  }

  private static ResponseEntity<Object> json(HttpStatus status, Object body) {
    return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
  }
}
