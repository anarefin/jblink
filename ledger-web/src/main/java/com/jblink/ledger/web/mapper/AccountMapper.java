package com.jblink.ledger.web.mapper;

import com.jblink.ledger.service.AccountService.Include;
import com.jblink.ledger.service.model.Account;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Identity;
import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.service.model.NewAccount;
import com.jblink.ledger.web.dto.request.CreateAccountRequest;
import com.jblink.ledger.web.dto.response.AccountResponse;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Accounts between the HTTP boundary and the service (05 §8). */
public final class AccountMapper {

  private AccountMapper() {}

  /** Blank values become {@code null}, as Jblink treats {@code ""} as not sent. */
  public static NewAccount toModel(CreateAccountRequest request) {
    Map<String, Object> meta = request.metaData();
    return new NewAccount(
        trimToNull(request.balanceId()),
        trimToNull(request.ledgerId()),
        trimToNull(request.identityId()),
        trimToNull(request.currency()),
        trimToNull(request.name()),
        trimToNull(request.number()),
        trimToNull(request.bankName()),
        meta == null ? Map.of() : meta);
  }

  /**
   * {@code include} values, each possibly comma-separated ({@code include=balance,identity} or
   * repeated {@code include=...}); unknown names are ignored, as in Jblink.
   */
  public static Set<Include> includes(List<String> values) {
    Set<Include> include = EnumSet.noneOf(Include.class);
    for (String value : values) {
      for (String part : value.split(",", -1)) {
        switch (part.strip().toLowerCase(Locale.ROOT)) {
          case "balance" -> include.add(Include.BALANCE);
          case "identity" -> include.add(Include.IDENTITY);
          case "ledger" -> include.add(Include.LEDGER);
          default -> {
            // ignored
          }
        }
      }
    }
    return include;
  }

  public static AccountResponse toResponse(Account a) {
    Ledger ledger = a.ledger();
    Balance balance = a.balance();
    Identity identity = a.identity();
    return new AccountResponse(
        a.accountId(),
        a.name(),
        a.number(),
        a.bankName(),
        a.currency(),
        a.balanceId(),
        a.identityId(),
        a.ledgerId(),
        ledger == null ? null : LedgerMapper.toResponse(ledger),
        balance == null ? null : BalanceMapper.toResponse(balance),
        identity == null ? null : IdentityMapper.toResponse(identity),
        a.createdAt(),
        a.metaData());
  }

  private static @Nullable String trimToNull(@Nullable String value) {
    if (value == null) {
      return null;
    }
    String trimmed = value.strip();
    return trimmed.isEmpty() ? null : trimmed;
  }
}
