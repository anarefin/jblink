package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.web.dto.request.CreateTenantRequest;
import com.jblink.ledger.web.dto.request.UpdateTenantRequest;
import com.jblink.ledger.web.dto.response.CreatedTenantResponse;
import com.jblink.ledger.web.dto.response.MasterKeyResponse;
import com.jblink.ledger.web.dto.response.TenantResponse;
import com.jblink.ledger.web.mapper.TenantMapper;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Platform-admin tenant management (07 §1, a new non-Jblink path). Only the platform admin reaches
 * it (security filter chain); it runs as the {@code ledger_admin} database role.
 */
@RestController
@Validated
@RequestMapping("/admin/tenants")
public class AdminTenantController {

  private final TenantService tenants;

  public AdminTenantController(TenantService tenants) {
    this.tenants = tenants;
  }

  @ApiResponse(responseCode = "201", description = "Created")
  @PostMapping
  public ResponseEntity<CreatedTenantResponse> create(
      @Valid @RequestBody CreateTenantRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(TenantMapper.toResponse(tenants.create(TenantMapper.toModel(request))));
  }

  @GetMapping
  public ResponseEntity<List<TenantResponse>> list(
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit,
      @RequestParam(defaultValue = "0") @Min(0) int offset) {
    return ResponseEntity.ok(
        tenants.list(limit, offset).stream().map(TenantMapper::toResponse).toList());
  }

  @GetMapping("/{id}")
  public ResponseEntity<TenantResponse> get(@PathVariable String id) {
    return ResponseEntity.ok(TenantMapper.toResponse(tenants.get(id)));
  }

  @PatchMapping("/{id}")
  public ResponseEntity<TenantResponse> update(
      @PathVariable String id, @Valid @RequestBody UpdateTenantRequest request) {
    return ResponseEntity.ok(
        TenantMapper.toResponse(tenants.update(id, TenantMapper.toModel(request))));
  }

  @PostMapping("/{id}/rotate-master-key")
  public ResponseEntity<MasterKeyResponse> rotateMasterKey(@PathVariable String id) {
    return ResponseEntity.ok(new MasterKeyResponse(tenants.rotateMasterKey(id)));
  }
}
