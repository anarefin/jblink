package com.jblink.ledger.web.controller;

import static com.jblink.ledger.web.controller.ResourceScopes.require;
import static com.jblink.ledger.web.controller.ResourceScopes.requireReadIfLinked;

import com.jblink.ledger.service.AccountService;
import com.jblink.ledger.service.AccountService.Include;
import com.jblink.ledger.service.domain.Scopes;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.web.dto.request.CreateAccountRequest;
import com.jblink.ledger.web.dto.request.FilterRequest;
import com.jblink.ledger.web.dto.response.AccountResponse;
import com.jblink.ledger.web.mapper.AccountMapper;
import com.jblink.ledger.web.mapper.FilterMapper;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.MultiValueMap;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Accounts (05 §8), a port of Jblink {@code api/accounts.go}.
 *
 * <p>Besides the {@code accounts} scope (checked by the scope matrix), an API key needs the scope
 * of every other resource a request touches (07 §5): creating without a {@code balance_id} creates
 * a balance ({@code balances:write}); defaulting the name reads the identity ({@code
 * identities:read}); each {@code include} embeds another resource ({@code balances:read}, {@code
 * identities:read}, {@code ledgers:read}); linking an existing {@code balance_id}, {@code
 * ledger_id} or {@code identity_id} needs that resource's read scope (item 15, security over
 * parity: Jblink asks only {@code accounts:write}). A {@code :write} scope also grants the read, as
 * on the {@code /filter} read queries. The master key and other callers pass, as everywhere.
 */
@RestController
@Validated
@RequestMapping("/accounts")
public class AccountController {

  /** Jblink {@code GetAllAccounts}: 20 per page unless {@code limit} says otherwise. */
  static final int DEFAULT_LIMIT = 20;

  private final AccountService accounts;

  public AccountController(AccountService accounts) {
    this.accounts = accounts;
  }

  @ApiResponse(responseCode = "201", description = "Created")
  @PostMapping
  public ResponseEntity<AccountResponse> create(
      @Valid @RequestBody CreateAccountRequest request,
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller) {
    if (isBlank(request.balanceId())) {
      require(caller, "balances", Scopes.WRITE);
      requireReadIfLinked(caller, "ledgers", request.ledgerId());
    } else {
      requireReadIfLinked(caller, "balances", request.balanceId());
    }
    requireReadIfLinked(caller, "identities", request.identityId());
    if (isBlank(request.name())) {
      require(caller, "identities", Scopes.READ);
    }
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
      @RequestParam(name = "include[]", required = false) @Nullable List<String> includeArray,
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller) {
    List<String> values = new ArrayList<>();
    if (include != null) {
      values.addAll(include);
    }
    if (includeArray != null) {
      values.addAll(includeArray);
    }
    Set<Include> embed = AccountMapper.includes(values);
    for (Include embedded : embed) {
      require(caller, resourceOf(embedded), Scopes.READ);
    }
    return ResponseEntity.ok(AccountMapper.toResponse(accounts.get(id, embed)));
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

  private static String resourceOf(Include include) {
    return switch (include) {
      case BALANCE -> "balances";
      case IDENTITY -> "identities";
      case LEDGER -> "ledgers";
    };
  }

  private static boolean isBlank(@Nullable String value) {
    return value == null || value.isBlank();
  }
}
