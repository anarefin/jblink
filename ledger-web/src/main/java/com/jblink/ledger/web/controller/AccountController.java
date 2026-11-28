package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.AccountService;
import com.jblink.ledger.web.dto.request.CreateAccountRequest;
import com.jblink.ledger.web.dto.request.FilterRequest;
import com.jblink.ledger.web.dto.response.AccountResponse;
import com.jblink.ledger.web.mapper.AccountMapper;
import com.jblink.ledger.web.mapper.FilterMapper;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Accounts (05 §8), a port of Blnk {@code api/accounts.go}. */
@RestController
@Validated
@RequestMapping("/accounts")
public class AccountController {

  /** Blnk {@code GetAllAccounts}: 20 per page unless {@code limit} says otherwise. */
  static final int DEFAULT_LIMIT = 20;

  private final AccountService accounts;

  public AccountController(AccountService accounts) {
    this.accounts = accounts;
  }

  @PostMapping
  public ResponseEntity<AccountResponse> create(@Valid @RequestBody CreateAccountRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(AccountMapper.toResponse(accounts.create(AccountMapper.toModel(request))));
  }

  /**
   * {@code include} is read as Gin's repeated {@code include}, as a comma-separated list, and as
   * {@code include[]}.
   */
  @GetMapping("/{id}")
  public ResponseEntity<AccountResponse> get(
      @PathVariable String id,
      @RequestParam(name = "include", required = false) @Nullable List<String> include,
      @RequestParam(name = "include[]", required = false) @Nullable List<String> includeArray) {
    List<String> values = new ArrayList<>();
    if (include != null) {
      values.addAll(include);
    }
    if (includeArray != null) {
      values.addAll(includeArray);
    }
    return ResponseEntity.ok(
        AccountMapper.toResponse(accounts.get(id, AccountMapper.includes(values))));
  }

  @GetMapping
  public ResponseEntity<List<AccountResponse>> list(
      @RequestParam MultiValueMap<String, String> params) {
    return ResponseEntity.ok(
        accounts.list(FilterMapper.fromQuery(params, DEFAULT_LIMIT)).data().stream()
            .map(AccountMapper::toResponse)
            .toList());
  }

  @PostMapping("/filter")
  public ResponseEntity<Object> filter(@RequestBody FilterRequest request) {
    return FilterMapper.toResponse(
        accounts.list(FilterMapper.fromBody(request)), AccountMapper::toResponse);
  }
}
