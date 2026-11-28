package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.AccountEntity;
import com.jblink.ledger.persistence.repository.AccountQueryRepository;
import com.jblink.ledger.persistence.repository.AccountRepository;
import com.jblink.ledger.service.AccountNumberGenerator;
import com.jblink.ledger.service.AccountService;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.IdentityService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.domain.GeneralLedgerIds;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.Account;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.Identity;
import com.jblink.ledger.service.model.NewAccount;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Accounts (05 §8, 08 §8) under RLS in the bound tenant, a port of Jblink {@code CreateAccount}.
 *
 * <p>{@link #create} is deliberately not transactional: it resolves the balance (only when one is
 * named, D-7), the ledger and the identity through their services, each in its own read-only
 * transaction and so under RLS (foreign-key checks would accept another tenant's rows), then calls
 * the generator with no transaction open, so a slow generator never holds a connection or locks.
 * Only then does {@link AccountWriter} store the balance and account in one transaction.
 *
 * <p>Nothing here logs the account number or a generator body.
 */
@Service
public class AccountServiceImpl implements AccountService {

  static final String NOT_FOUND = "Account not found";
  static final String CREATED_METRIC = "ledger.account.created.total";
  static final String GENERATION_FAILED = "failed to generate account number";
  static final String IDENTITY_REQUIRED =
      "Identity ID is required when the balance has no identity";
  static final String NUMBER_REQUIRED =
      "number and bank_name are required when account number auto-generation is disabled";
  private static final String LEDGER_ID = "ledger_id";

  private final AccountRepository accounts;
  private final AccountQueryRepository queries;
  private final AccountWriter writer;
  private final BalanceService balances;
  private final IdentityService identities;
  private final LedgerService ledgers;
  private final ObjectProvider<AccountNumberGenerator> generator;
  private final MeterRegistry meters;

  public AccountServiceImpl(
      AccountRepository accounts,
      AccountQueryRepository queries,
      AccountWriter writer,
      BalanceService balances,
      IdentityService identities,
      LedgerService ledgers,
      ObjectProvider<AccountNumberGenerator> generator,
      ObjectProvider<MeterRegistry> meters) {
    this.accounts = accounts;
    this.queries = queries;
    this.writer = writer;
    this.balances = balances;
    this.identities = identities;
    this.ledgers = ledgers;
    this.generator = generator;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public Account create(NewAccount request) {
    String tenant = TenantContext.require();
    String balanceId = request.balanceId();
    String ledgerId;
    String currency;
    @Nullable String identityId;
    if (balanceId != null) {
      // 08 §8: the balance's ledger, identity and currency override the request.
      Balance balance = balances.get(balanceId, false);
      ledgerId = balance.ledgerId();
      currency = balance.currency();
      identityId = balance.identityId() != null ? balance.identityId() : request.identityId();
    } else {
      ledgerId =
          required(request.ledgerId(), "Ledger ID is required when Balance ID is not provided");
      currency =
          required(request.currency(), "currency is required when Balance ID is not provided");
      identityId = request.identityId();
      ledgers.get(ledgerId);
    }
    if (identityId == null) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, IDENTITY_REQUIRED);
    }
    Identity identity = identities.get(identityId);
    String name = request.name() != null ? request.name() : defaultName(identity);

    String number = request.number();
    String bankName = request.bankName();
    if (number == null || bankName == null) {
      AccountNumberGenerator.Generated generated = generate();
      number = number != null ? number : generated.accountNumber();
      bankName = bankName != null ? bankName : generated.bankName();
    }

    AccountEntity saved =
        writer.write(
            new AccountWriter.Resolved(
                balanceId,
                ledgerId,
                identityId,
                currency,
                name,
                number,
                bankName,
                request.metaData()));
    LedgerMetrics.counter(meters, CREATED_METRIC).increment();
    AuditLog.event("account_created")
        .with("tenant_id", tenant)
        .with("account_id", saved.getAccountId())
        .with("balance_id", saved.getBalanceId())
        .info();
    return toModel(saved);
  }

  @Override
  @Transactional(readOnly = true)
  public Account get(String accountId, Set<Include> include) {
    Account account =
        toModel(
            accounts
                .findByAccountId(accountId)
                .orElseThrow(() -> new NotFoundException(ErrorCode.ACC_NOT_FOUND, NOT_FOUND)));
    if (include.isEmpty()) {
      return account;
    }
    return account.embedding(
        include.contains(Include.BALANCE) ? balances.get(account.balanceId(), false) : null,
        include.contains(Include.IDENTITY) ? identities.get(account.identityId()) : null,
        include.contains(Include.LEDGER) ? ledgers.get(account.ledgerId()) : null);
  }

  @Override
  @Transactional(readOnly = true)
  public FilteredPage<Account> list(FilterQuery query) {
    String tenant = TenantContext.require();
    FilterQuery stored = query.mapFilters(f -> GeneralLedgerIds.toStored(f, LEDGER_ID, tenant));
    List<Account> page = queries.find(stored).stream().map(AccountServiceImpl::toModel).toList();
    return new FilteredPage<>(page, query.includeCount() ? queries.count(stored) : null);
  }

  /** Jblink {@code applyExternalAccount}, outside any transaction; the body is never logged. */
  private AccountNumberGenerator.Generated generate() {
    AccountNumberGenerator external = generator.getIfAvailable();
    if (external == null || !external.enabled()) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, NUMBER_REQUIRED);
    }
    AccountNumberGenerator.Generated generated;
    try {
      generated = external.generate();
    } catch (RuntimeException e) {
      throw new InternalErrorException(ErrorCode.ACC_GENERATION_FAILED, GENERATION_FAILED, null, e);
    }
    if (generated.accountNumber().isBlank() || generated.bankName().isBlank()) {
      throw new InternalErrorException(ErrorCode.ACC_GENERATION_FAILED, GENERATION_FAILED);
    }
    return generated;
  }

  /** 08 §8: the organisation name, else {@code first_name + " " + last_name}. */
  static String defaultName(Identity identity) {
    String organisation = identity.organizationName();
    if (organisation != null && !organisation.isBlank()) {
      return organisation;
    }
    return (Objects.requireNonNullElse(identity.firstName(), "")
            + " "
            + Objects.requireNonNullElse(identity.lastName(), ""))
        .strip();
  }

  private static String required(@Nullable String value, String message) {
    if (value == null) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, message);
    }
    return value;
  }

  private static Account toModel(AccountEntity e) {
    return new Account(
        e.getAccountId(),
        e.getName(),
        e.getNumber(),
        e.getBankName(),
        e.getCurrency(),
        e.getBalanceId(),
        e.getIdentityId(),
        GeneralLedgerIds.toPublic(e.getLedgerId()),
        Objects.requireNonNull(e.getCreatedAt(), "created_at"),
        e.getMetaData(),
        null,
        null,
        null);
  }
}
