package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.web.advice.ErrorShape;
import com.jblink.ledger.web.dto.request.HookRequest;
import com.jblink.ledger.web.dto.response.HookResponse;
import com.jblink.ledger.web.mapper.HookMapper;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
 * Hooks (05 §12, 08 §2; port of Jblink {@code api/hooks.go}). Only the tenant master key, a {@code
 * tenant_admin} JWT or an API key with {@code hooks:*} gets here (ScopeMatrix, 07 §5); errors use
 * the bare shape ({@link ErrorShape.Shape#BARE}, 06 §1).
 */
@RestController
@ErrorShape(ErrorShape.Shape.BARE)
@RequestMapping("/hooks")
public class HooksController {

  static final String DELETED = "hook deleted successfully";

  private final HookService hooks;

  public HooksController(HookService hooks) {
    this.hooks = hooks;
  }

  @ApiResponse(responseCode = "201", description = "Created")
  @PostMapping
  public ResponseEntity<HookResponse> create(@RequestBody HookRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(HookMapper.toResponse(hooks.create(HookMapper.toModel(request))));
  }

  @PutMapping("/{id}")
  public ResponseEntity<HookResponse> update(
      @PathVariable String id, @RequestBody HookRequest request) {
    return ResponseEntity.ok(HookMapper.toResponse(hooks.update(id, HookMapper.toModel(request))));
  }

  @GetMapping("/{id}")
  public ResponseEntity<HookResponse> get(@PathVariable String id) {
    return ResponseEntity.ok(HookMapper.toResponse(hooks.get(id)));
  }

  @GetMapping
  public ResponseEntity<List<HookResponse>> list(
      @RequestParam(required = false) @Nullable String type) {
    HookType filter =
        type == null || type.isEmpty()
            ? null
            : HookType.parse(type)
                .orElseThrow(() ->
                    new ValidationException(
                        ErrorCode.HOOK_INVALID,
                        "type must be PRE_TRANSACTION or POST_TRANSACTION"));
    return ResponseEntity.ok(hooks.list(filter).stream().map(HookMapper::toResponse).toList());
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<Map<String, String>> delete(@PathVariable String id) {
    hooks.delete(id);
    return ResponseEntity.ok(Map.of("message", DELETED));
  }
}
