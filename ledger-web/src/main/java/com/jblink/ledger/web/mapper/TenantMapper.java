package com.jblink.ledger.web.mapper;

import com.jblink.ledger.service.model.CreatedTenant;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.service.model.TenantPatch;
import com.jblink.ledger.service.model.TenantStatus;
import com.jblink.ledger.web.dto.request.CreateTenantRequest;
import com.jblink.ledger.web.dto.request.UpdateTenantRequest;
import com.jblink.ledger.web.dto.response.CreatedTenantResponse;
import com.jblink.ledger.web.dto.response.TenantResponse;
import java.util.Map;

/** Admin tenant DTOs to and from service models (hand-written: a handful of flat records). */
public final class TenantMapper {

  private TenantMapper() {}

  public static NewTenant toModel(CreateTenantRequest request) {
    return new NewTenant(
        request.name().trim(),
        request.masterKey(),
        request.webhookUrl(),
        request.webhookSecret(),
        request.webhookHeaders() == null ? Map.of() : request.webhookHeaders(),
        request.settings() == null ? Map.of() : request.settings());
  }

  public static TenantPatch toModel(UpdateTenantRequest request) {
    return new TenantPatch(
        request.status() == null ? null : TenantStatus.valueOf(request.status()),
        request.webhookUrl(),
        request.webhookSecret(),
        request.webhookHeaders(),
        request.settings());
  }

  public static TenantResponse toResponse(Tenant tenant) {
    return new TenantResponse(
        tenant.tenantId(),
        tenant.name(),
        tenant.status().name(),
        tenant.webhookUrl(),
        tenant.webhookSecretSet(),
        tenant.webhookHeaders(),
        tenant.settings(),
        tenant.createdAt());
  }

  public static CreatedTenantResponse toResponse(CreatedTenant created) {
    Tenant tenant = created.tenant();
    return new CreatedTenantResponse(
        tenant.tenantId(),
        tenant.name(),
        tenant.status().name(),
        created.masterKey(),
        tenant.createdAt());
  }
}
