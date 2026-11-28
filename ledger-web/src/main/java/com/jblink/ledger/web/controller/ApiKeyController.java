package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.service.ApiKeyService;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.web.dto.request.CreateApiKeyRequest;
import com.jblink.ledger.web.dto.response.ApiKeyResponse;
import com.jblink.ledger.web.mapper.ApiKeyMapper;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant API keys (05 §12, 07 §4.3), port of Jblink {@code api/apikeys.go}. The caller is the
 * request's tenant credential; the owner and scope-escalation rules are applied by the service.
 */
@RestController
@Validated
@RequestMapping("/api-keys")
public class ApiKeyController {

  static final String MISSING_PRINCIPAL = "authenticated API key principal missing";

  private final ApiKeyService apiKeys;

  public ApiKeyController(ApiKeyService apiKeys) {
    this.apiKeys = apiKeys;
  }

  @ApiResponse(responseCode = "201", description = "Created")
  @PostMapping
  public ResponseEntity<ApiKeyResponse> create(
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller,
      @Valid @RequestBody CreateApiKeyRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            ApiKeyMapper.toResponse(
                apiKeys.create(required(caller), ApiKeyMapper.toModel(request))));
  }

  @GetMapping
  public ResponseEntity<List<ApiKeyResponse>> list(
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller,
      @RequestParam(required = false) @Nullable String owner) {
    return ResponseEntity.ok(
        apiKeys.list(required(caller), owner).stream().map(ApiKeyMapper::toResponse).toList());
  }

  @ApiResponse(responseCode = "204", description = "Revoked")
  @DeleteMapping("/{id}")
  public ResponseEntity<Void> revoke(
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller,
      @PathVariable String id,
      @RequestParam(required = false) @Nullable String owner) {
    apiKeys.revoke(required(caller), id, owner);
    return ResponseEntity.noContent().build();
  }

  /** Without authentication ({@code secure=false}) there is no owner to act for (Jblink). */
  private static Caller required(@Nullable Caller caller) {
    if (caller == null) {
      throw new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, MISSING_PRINCIPAL);
    }
    return caller;
  }
}
