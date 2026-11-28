package com.jblink.ledger.web.mapper;

import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.NewHook;
import com.jblink.ledger.web.dto.request.HookRequest;
import com.jblink.ledger.web.dto.response.HookResponse;

/** Hook request and response mapping (05 §12). */
public final class HookMapper {

  private HookMapper() {}

  public static NewHook toModel(HookRequest r) {
    return new NewHook(r.name(), r.url(), r.type(), r.active(), r.timeout(), r.retryCount());
  }

  public static HookResponse toResponse(Hook h) {
    return new HookResponse(
        h.hookId(),
        h.name(),
        h.url(),
        h.type().name(),
        h.active(),
        h.timeout(),
        h.retryCount(),
        h.createdAt(),
        h.lastRun(),
        h.lastSuccess());
  }
}
