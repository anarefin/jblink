package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.IdentityService;
import com.jblink.ledger.service.IdentityService.Mode;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.web.dto.request.FilterRequest;
import com.jblink.ledger.web.dto.request.IdentityFieldsRequest;
import com.jblink.ledger.web.dto.request.IdentityRequest;
import com.jblink.ledger.web.dto.response.IdentityResponse;
import com.jblink.ledger.web.mapper.FilterMapper;
import com.jblink.ledger.web.mapper.IdentityMapper;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.MultiValueMap;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Identities and PII tokenization (05 §7, 07 §8), a port of Jblink {@code api/identity.go}.
 * Tokenizing defaults to Jblink's format-preserving mode; {@code ?mode=standard} stores the bare
 * AES-GCM token instead.
 */
@RestController
@Validated
@RequestMapping("/identities")
public class IdentityController {

  /** Jblink {@code GetAllIdentities}: 20 per page unless {@code limit} says otherwise. */
  static final int DEFAULT_LIMIT = 20;

  private final IdentityService identities;

  public IdentityController(IdentityService identities) {
    this.identities = identities;
  }

  @ApiResponse(responseCode = "201", description = "Created")
  @PostMapping
  public ResponseEntity<IdentityResponse> create(@RequestBody IdentityRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(IdentityMapper.toResponse(identities.create(IdentityMapper.toModel(request))));
  }

  @GetMapping("/{id}")
  public ResponseEntity<IdentityResponse> get(@PathVariable String id) {
    return ResponseEntity.ok(IdentityMapper.toResponse(identities.get(id)));
  }

  @PutMapping("/{id}")
  public ResponseEntity<Map<String, String>> update(
      @PathVariable String id, @RequestBody IdentityRequest request) {
    identities.update(id, IdentityMapper.toModel(request));
    return ResponseEntity.ok(Map.of("message", "Identity updated successfully"));
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<Map<String, String>> delete(@PathVariable String id) {
    identities.delete(id);
    return ResponseEntity.ok(Map.of("message", "Identity deleted successfully"));
  }

  @GetMapping
  public ResponseEntity<List<IdentityResponse>> list(
      @RequestParam MultiValueMap<String, String> params) {
    return ResponseEntity.ok(
        identities.list(FilterMapper.fromQuery(params, DEFAULT_LIMIT)).data().stream()
            .map(IdentityMapper::toResponse)
            .toList());
  }

  @PostMapping("/filter")
  public ResponseEntity<Object> filter(@RequestBody FilterRequest request) {
    return FilterMapper.toResponse(
        identities.list(FilterMapper.fromBody(request)), IdentityMapper::toResponse);
  }

  @GetMapping("/{id}/tokenized-fields")
  public ResponseEntity<Map<String, List<String>>> tokenizedFields(@PathVariable String id) {
    return ResponseEntity.ok(Map.of("tokenized_fields", identities.tokenizedFields(id)));
  }

  @PostMapping("/{id}/tokenize/{field}")
  public ResponseEntity<Map<String, String>> tokenizeField(
      @PathVariable String id,
      @PathVariable String field,
      @RequestParam(required = false) @Nullable String mode) {
    identities.tokenize(id, List.of(field), mode(mode));
    return ResponseEntity.ok(Map.of("message", "Field tokenized successfully"));
  }

  @PostMapping("/{id}/tokenize")
  public ResponseEntity<Map<String, String>> tokenize(
      @PathVariable String id,
      @RequestBody IdentityFieldsRequest request,
      @RequestParam(required = false) @Nullable String mode) {
    List<String> fields = request.fields();
    if (fields == null || fields.isEmpty()) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR, "at least one field must be specified");
    }
    identities.tokenize(id, fields, mode(mode));
    return ResponseEntity.ok(Map.of("message", "Fields tokenized successfully"));
  }

  @GetMapping("/{id}/detokenize/{field}")
  public ResponseEntity<Map<String, String>> detokenizeField(
      @PathVariable String id,
      @PathVariable String field,
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller) {
    String value = identities.detokenize(id, List.of(field), principal(caller)).get(field);
    return ResponseEntity.ok(Map.of("field", field, "value", value == null ? "" : value));
  }

  @PostMapping("/{id}/detokenize")
  public ResponseEntity<Map<String, Map<String, String>>> detokenize(
      @PathVariable String id,
      @RequestBody(required = false) @Nullable IdentityFieldsRequest request,
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller) {
    List<String> sent = request == null ? null : request.fields();
    List<String> fields = sent == null ? List.of() : sent;
    return ResponseEntity.ok(
        Map.of("fields", identities.detokenize(id, fields, principal(caller))));
  }

  private static Mode mode(@Nullable String mode) {
    if (mode == null || mode.isBlank() || "format_preserving".equals(mode)) {
      return Mode.FORMAT_PRESERVING;
    }
    if ("standard".equals(mode)) {
      return Mode.STANDARD;
    }
    throw new ValidationException(
        ErrorCode.GEN_VALIDATION_ERROR, "mode must be standard or format_preserving");
  }

  /** The audit principal: the API key id or {@code master_key}, never the credential. */
  private static String principal(@Nullable Caller caller) {
    return caller == null ? "unknown" : caller.getName();
  }
}
