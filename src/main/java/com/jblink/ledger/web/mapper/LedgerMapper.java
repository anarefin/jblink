package com.jblink.ledger.web.mapper;

import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.web.dto.request.CreateLedgerRequest;
import com.jblink.ledger.web.dto.response.LedgerResponse;
import java.util.Map;

/** Ledger DTOs to and from service models (hand-written: flat records). */
public final class LedgerMapper {

  private LedgerMapper() {}

  public static NewLedger toModel(CreateLedgerRequest request) {
    Map<String, Object> metaData = request.metaData();
    return new NewLedger(request.name(), metaData == null ? Map.of() : metaData);
  }

  public static LedgerResponse toResponse(Ledger ledger) {
    return new LedgerResponse(
        ledger.ledgerId(), ledger.name(), ledger.createdAt(), ledger.metaData());
  }
}
