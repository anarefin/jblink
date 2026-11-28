package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.IdentityEntity;
import com.jblink.ledger.persistence.repository.IdentityQueryRepository;
import com.jblink.ledger.persistence.repository.IdentityRepository;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.service.IdentityService;
import com.jblink.ledger.service.TokenizationKeyService;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.domain.PiiTokenizer;
import com.jblink.ledger.service.domain.TokenizableField;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.Identity;
import com.jblink.ledger.service.model.IdentityFields;
import com.jblink.ledger.service.model.MetadataUpdated;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Identities (05 §7) under RLS in the bound tenant. Field updates and tokenization lock the row, so
 * the {@code tokenized_fields} record is read and written without racing. Nothing here logs a field
 * value: audit lines carry ids and field names only (09 §2).
 */
@Service
@Transactional
public class IdentityServiceImpl implements IdentityService {

  static final String NOT_FOUND = "Identity not found";
  static final String CREATED_EVENT = "identity.created";
  static final String AGGREGATE_TYPE = "identity";
  static final String REFERENCED =
      "identity is referenced by a balance or account and cannot be deleted";
  private static final String IDENTITY_ID = "identity_id";
  private static final String TENANT_ID = "tenant_id";

  /** A client-settable text column: how to read and write it on the entity. */
  private record Column(
      String name,
      Function<IdentityFields, @Nullable String> fromRequest,
      Function<IdentityEntity, @Nullable String> getter,
      BiConsumer<IdentityEntity, @Nullable String> setter) {}

  private static final List<Column> COLUMNS =
      List.of(
          new Column(
              "identity_type",
              IdentityFields::identityType,
              IdentityEntity::getIdentityType,
              IdentityEntity::setIdentityType),
          new Column(
              "first_name",
              IdentityFields::firstName,
              IdentityEntity::getFirstName,
              IdentityEntity::setFirstName),
          new Column(
              "last_name",
              IdentityFields::lastName,
              IdentityEntity::getLastName,
              IdentityEntity::setLastName),
          new Column(
              "other_names",
              IdentityFields::otherNames,
              IdentityEntity::getOtherNames,
              IdentityEntity::setOtherNames),
          new Column(
              "gender",
              IdentityFields::gender,
              IdentityEntity::getGender,
              IdentityEntity::setGender),
          new Column(
              "email_address",
              IdentityFields::emailAddress,
              IdentityEntity::getEmailAddress,
              IdentityEntity::setEmailAddress),
          new Column(
              "phone_number",
              IdentityFields::phoneNumber,
              IdentityEntity::getPhoneNumber,
              IdentityEntity::setPhoneNumber),
          new Column(
              "nationality",
              IdentityFields::nationality,
              IdentityEntity::getNationality,
              IdentityEntity::setNationality),
          new Column(
              "organization_name",
              IdentityFields::organizationName,
              IdentityEntity::getOrganizationName,
              IdentityEntity::setOrganizationName),
          new Column(
              "category",
              IdentityFields::category,
              IdentityEntity::getCategory,
              IdentityEntity::setCategory),
          new Column(
              "street",
              IdentityFields::street,
              IdentityEntity::getStreet,
              IdentityEntity::setStreet),
          new Column(
              "country",
              IdentityFields::country,
              IdentityEntity::getCountry,
              IdentityEntity::setCountry),
          new Column(
              "state", IdentityFields::state, IdentityEntity::getState, IdentityEntity::setState),
          new Column(
              "post_code",
              IdentityFields::postCode,
              IdentityEntity::getPostCode,
              IdentityEntity::setPostCode),
          new Column(
              "city", IdentityFields::city, IdentityEntity::getCity, IdentityEntity::setCity));

  private static final Map<TokenizableField, Column> TOKENIZABLE =
      Arrays.stream(TokenizableField.values())
          .collect(
              Collectors.toMap(
                  f -> f,
                  f ->
                      COLUMNS.stream()
                          .filter(c -> c.name().equals(f.apiName()))
                          .findFirst()
                          .orElseThrow()));

  private final IdentityRepository identities;
  private final IdentityQueryRepository queries;
  private final OutboxEventRepository outbox;
  private final OutboxProperties outboxProperties;
  private final TokenizationKeyService keys;
  private final IdGenerator ids;
  private final ApplicationEventPublisher events;
  private final SecureRandom random = new SecureRandom();

  public IdentityServiceImpl(
      IdentityRepository identities,
      IdentityQueryRepository queries,
      OutboxEventRepository outbox,
      OutboxProperties outboxProperties,
      TokenizationKeyService keys,
      IdGenerator ids,
      ApplicationEventPublisher events) {
    this.identities = identities;
    this.queries = queries;
    this.outbox = outbox;
    this.outboxProperties = outboxProperties;
    this.keys = keys;
    this.ids = ids;
    this.events = events;
  }

  @Override
  public Identity create(IdentityFields fields) {
    String tenant = TenantContext.require();
    IdentityEntity entity = new IdentityEntity(ids.next("idt"));
    COLUMNS.forEach(c -> c.setter().accept(entity, c.fromRequest().apply(fields)));
    entity.setDob(fields.dob());
    Map<String, Object> meta = fields.metaData();
    entity.setMetaData(TokenizableField.clientOwned(meta == null ? Map.of() : meta));
    IdentityEntity saved = identities.saveAndFlush(entity);

    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("event", CREATED_EVENT);
    payload.put(IDENTITY_ID, saved.getIdentityId());
    long eventId =
        outbox.insert(
            OutboxEventType.WEBHOOK.name(),
            AGGREGATE_TYPE,
            saved.getIdentityId(),
            CREATED_EVENT + ":" + saved.getIdentityId(),
            payload,
            outboxProperties.maxAttempts());
    events.publishEvent(new OutboxEventsWritten(List.of(eventId)));
    AuditLog.event("identity_created")
        .with(TENANT_ID, tenant)
        .with(IDENTITY_ID, saved.getIdentityId())
        .info();
    return toModel(saved);
  }

  @Override
  @Transactional(readOnly = true)
  public Identity get(String identityId) {
    return toModel(load(identityId));
  }

  @Override
  public void update(String identityId, IdentityFields fields) {
    String tenant = TenantContext.require();
    IdentityEntity entity = locked(identityId);
    Set<TokenizableField> tokenized = TokenizableField.tokenized(entity.getMetaData());
    @Nullable PiiTokenizer tokenizer = null;
    boolean changed = false;
    for (Column column : COLUMNS) {
      String value = column.fromRequest().apply(fields);
      if (value == null || value.isEmpty()) {
        continue;
      }
      TokenizableField field = TokenizableField.parse(column.name()).orElse(null);
      if (field != null && tokenized.contains(field)) {
        // A tokenized field never goes back to plaintext: the new value gets the old mode.
        if (tokenizer == null) {
          tokenizer = tokenizer(tenant);
        }
        String current = column.getter().apply(entity);
        boolean fpt = current != null && current.startsWith(PiiTokenizer.FPT_PREFIX);
        value = fpt ? tokenizer.tokenizeFormatPreserving(value) : tokenizer.tokenize(value);
      }
      column.setter().accept(entity, value);
      changed = true;
    }
    if (fields.dob() != null) {
      entity.setDob(fields.dob());
      changed = true;
    }
    Map<String, Object> patch = fields.metaData();
    Map<String, Object> applied = null;
    if (patch != null) {
      applied = TokenizableField.clientOwned(patch);
      Map<String, Object> merged = new LinkedHashMap<>(entity.getMetaData());
      merged.putAll(applied);
      entity.setMetaData(merged);
      changed = true;
    }
    if (!changed) {
      throw new ValidationException(ErrorCode.GEN_BAD_REQUEST, "No fields provided for update");
    }
    IdentityEntity saved = identities.saveAndFlush(entity);
    if (applied != null) {
      events.publishEvent(
          new MetadataUpdated(tenant, AGGREGATE_TYPE, identityId, applied, saved.getMetaData()));
    }
    AuditLog.event("identity_updated").with(TENANT_ID, tenant).with(IDENTITY_ID, identityId).info();
  }

  @Override
  @Transactional(readOnly = true)
  public FilteredPage<Identity> list(FilterQuery query) {
    List<Identity> page = queries.find(query).stream().map(IdentityServiceImpl::toModel).toList();
    return new FilteredPage<>(page, query.includeCount() ? queries.count(query) : null);
  }

  @Override
  public void delete(String identityId) {
    String tenant = TenantContext.require();
    int deleted;
    try {
      deleted = identities.deleteByIdentityId(identityId);
    } catch (DataIntegrityViolationException e) {
      // 08 §7: a balance or account still names it (the foreign key refused the delete).
      throw new ConflictException(ErrorCode.GEN_CONFLICT, REFERENCED, null, e);
    }
    if (deleted == 0) {
      throw notFound();
    }
    AuditLog.event("identity_deleted").with(TENANT_ID, tenant).with(IDENTITY_ID, identityId).info();
  }

  @Override
  public void tokenize(String identityId, List<String> fields, Mode mode) {
    String tenant = TenantContext.require();
    if (fields.isEmpty()) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR, "at least one field must be specified");
    }
    Set<TokenizableField> requested = new LinkedHashSet<>();
    for (String name : fields) {
      requested.add(
          TokenizableField.parse(name)
              .orElseThrow(() ->
                  new ValidationException(
                      ErrorCode.IDT_FIELD_NOT_TOKENIZABLE,
                      "field %s is not tokenizable".formatted(name))));
    }
    IdentityEntity entity = locked(identityId);
    Set<TokenizableField> tokenized = TokenizableField.tokenized(entity.getMetaData());
    for (TokenizableField field : requested) {
      if (tokenized.contains(field)) {
        throw new ConflictException(
            ErrorCode.IDT_FIELD_ALREADY_TOKENIZED,
            "field %s is already tokenized".formatted(field.apiName()));
      }
    }
    PiiTokenizer tokenizer = tokenizer(tenant);
    for (TokenizableField field : requested) {
      Column column = column(field);
      String value = Objects.requireNonNullElse(column.getter().apply(entity), "");
      column
          .setter()
          .accept(
              entity,
              mode == Mode.STANDARD
                  ? tokenizer.tokenize(value)
                  : tokenizer.tokenizeFormatPreserving(value));
      tokenized.add(field);
    }
    entity.setMetaData(TokenizableField.withTokenized(entity.getMetaData(), tokenized));
    identities.saveAndFlush(entity);
    AuditLog.event("identity_tokenized")
        .with(TENANT_ID, tenant)
        .with(IDENTITY_ID, identityId)
        .with("fields", names(requested))
        .with("mode", mode.name().toLowerCase(java.util.Locale.ROOT))
        .info();
  }

  @Override
  @Transactional(readOnly = true)
  public Map<String, String> detokenize(String identityId, List<String> fields, String principal) {
    String tenant = TenantContext.require();
    String outcome = "failed";
    Set<TokenizableField> audited = new TreeSet<>();
    try {
      IdentityEntity entity = load(identityId);
      Set<TokenizableField> tokenized = TokenizableField.tokenized(entity.getMetaData());
      Map<String, TokenizableField> wanted = new LinkedHashMap<>();
      if (fields.isEmpty()) {
        tokenized.forEach(f -> wanted.put(f.apiName(), f));
      } else {
        for (String name : fields) {
          TokenizableField field = TokenizableField.parse(name).orElse(null);
          if (field == null || !tokenized.contains(field)) {
            throw new ValidationException(
                ErrorCode.IDT_FIELD_NOT_TOKENIZED, "field %s is not tokenized".formatted(name));
          }
          wanted.put(name, field);
        }
      }
      audited.addAll(wanted.values());
      Map<String, String> plain = new LinkedHashMap<>();
      if (wanted.isEmpty()) {
        outcome = "ok";
        return plain;
      }
      PiiTokenizer tokenizer = tokenizer(tenant);
      for (Map.Entry<String, TokenizableField> e : wanted.entrySet()) {
        String token = Objects.requireNonNullElse(column(e.getValue()).getter().apply(entity), "");
        try {
          plain.put(e.getKey(), tokenizer.detokenize(token));
        } catch (PiiTokenizer.InvalidTokenException ex) {
          throw new InternalErrorException(
              ErrorCode.GEN_INTERNAL,
              "stored token for field %s does not open under the tenant key"
                  .formatted(e.getValue().apiName()),
              null,
              ex);
        }
      }
      outcome = "ok";
      return plain;
    } finally {
      // 07 §8, §11: every call is audited, with names only and never a value.
      AuditLog.event("identity_detokenized")
          .with(TENANT_ID, tenant)
          .with("principal", principal)
          .with(IDENTITY_ID, identityId)
          .with("fields", audited.isEmpty() ? "-" : names(audited))
          .with("outcome", outcome)
          .info();
    }
  }

  @Override
  @Transactional(readOnly = true)
  public List<String> tokenizedFields(String identityId) {
    return TokenizableField.tokenized(load(identityId).getMetaData()).stream()
        .map(TokenizableField::apiName)
        .toList();
  }

  private PiiTokenizer tokenizer(String tenant) {
    byte[] key = keys.dataKey(tenant);
    try {
      return PiiTokenizer.withKey(key, random);
    } finally {
      Arrays.fill(key, (byte) 0);
    }
  }

  private static Column column(TokenizableField field) {
    return Objects.requireNonNull(TOKENIZABLE.get(field), field.apiName());
  }

  private IdentityEntity load(String identityId) {
    return identities.findByIdentityId(identityId).orElseThrow(IdentityServiceImpl::notFound);
  }

  private IdentityEntity locked(String identityId) {
    return identities
        .findByIdentityIdForUpdate(identityId)
        .orElseThrow(IdentityServiceImpl::notFound);
  }

  private static NotFoundException notFound() {
    return new NotFoundException(ErrorCode.IDT_NOT_FOUND, NOT_FOUND);
  }

  private static String names(Set<TokenizableField> fields) {
    return fields.stream().map(TokenizableField::apiName).collect(Collectors.joining(","));
  }

  private static Identity toModel(IdentityEntity e) {
    return new Identity(
        e.getIdentityId(),
        e.getIdentityType(),
        e.getFirstName(),
        e.getLastName(),
        e.getOtherNames(),
        e.getGender(),
        e.getEmailAddress(),
        e.getPhoneNumber(),
        e.getNationality(),
        e.getOrganizationName(),
        e.getCategory(),
        e.getStreet(),
        e.getCountry(),
        e.getState(),
        e.getPostCode(),
        e.getCity(),
        e.getDob(),
        Objects.requireNonNull(e.getCreatedAt(), "created_at"),
        e.getMetaData());
  }
}
