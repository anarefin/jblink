package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.web.dto.request.CreateLedgerRequest;
import com.jblink.ledger.web.dto.request.FilterRequest;
import com.jblink.ledger.web.dto.request.UpdateLedgerRequest;
import com.jblink.ledger.web.dto.response.LedgerResponse;
import com.jblink.ledger.web.mapper.FilterMapper;
import com.jblink.ledger.web.mapper.LedgerMapper;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Ledgers (05 §2), a port of Jblink {@code api/ledger.go}. */
@RestController
@Validated
@RequestMapping("/ledgers")
public class LedgerController {

  /** 05 §13.1: ledgers page by 10 unless {@code limit} says otherwise. */
  static final int DEFAULT_LIMIT = 10;

  private final LedgerService ledgers;

  public LedgerController(LedgerService ledgers) {
    this.ledgers = ledgers;
  }

  @ApiResponse(responseCode = "201", description = "Created")
  @PostMapping
  public ResponseEntity<LedgerResponse> create(@Valid @RequestBody CreateLedgerRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(LedgerMapper.toResponse(ledgers.create(LedgerMapper.toModel(request))));
  }

  @GetMapping("/{id}")
  public ResponseEntity<LedgerResponse> get(@PathVariable String id) {
    return ResponseEntity.ok(LedgerMapper.toResponse(ledgers.get(id)));
  }

  @PutMapping("/{id}")
  public ResponseEntity<LedgerResponse> rename(
      @PathVariable String id, @Valid @RequestBody UpdateLedgerRequest request) {
    return ResponseEntity.ok(LedgerMapper.toResponse(ledgers.rename(id, request.name())));
  }

  @GetMapping
  public ResponseEntity<List<LedgerResponse>> list(
      @RequestParam MultiValueMap<String, String> params) {
    return ResponseEntity.ok(
        ledgers.list(FilterMapper.fromQuery(params, DEFAULT_LIMIT)).data().stream()
            .map(LedgerMapper::toResponse)
            .toList());
  }

  @PostMapping("/filter")
  public ResponseEntity<Object> filter(@RequestBody FilterRequest request) {
    return FilterMapper.toResponse(
        ledgers.list(FilterMapper.fromBody(request)), LedgerMapper::toResponse);
  }
}
