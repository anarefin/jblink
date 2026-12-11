package com.jblink.ledger.service;

import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.Identity;
import com.jblink.ledger.service.model.IdentityFields;
import java.util.List;
import java.util.Map;

/**
 * Identities of the bound tenant (05 §7, 08 §7) and their PII tokenization (07 §8), a port of
 * Jblink {@code identity.go}. Field names are the snake_case API names (Jblink's camelCase is
 * accepted). {@code meta_data.tokenized_fields} is server-owned: clients can neither set nor clear
 * it.
 */
public interface IdentityService {

  /** How a field is tokenized (07 §8). */
  enum Mode {
    /** {@code base64(nonce || ciphertext || tag)}. */
    STANDARD,
    /** {@code FPT:<visible>:<token>}, Jblink's default for identity fields. */
    FORMAT_PRESERVING
  }

  /**
   * Creates an identity {@code idt_<uuidv7>} and emits the {@code identity.created} ledger event.
   */
  Identity create(IdentityFields fields);

  /**
   * One identity, tokens as stored.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code IDT_NOT_FOUND}
   */
  Identity get(String identityId);

  /**
   * Sets every non-empty field and merges {@code meta_data}. A new value for a tokenized field is
   * tokenized again, so the ledger never stores it in plaintext.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code IDT_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ValidationException {@code GEN_BAD_REQUEST} when
   *     nothing was sent
   */
  void update(String identityId, IdentityFields fields);

  /** A filtered page (05 §13) over the identities whitelist. */
  FilteredPage<Identity> list(FilterQuery query);

  /**
   * Hard delete.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code IDT_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ConflictException {@code GEN_CONFLICT} while a
   *     balance or account references it
   */
  void delete(String identityId);

  /**
   * Tokenizes the fields, all or none.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code
   *     IDT_FIELD_NOT_TOKENIZABLE}
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code IDT_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ConflictException {@code
   *     IDT_FIELD_ALREADY_TOKENIZED}
   * @throws com.jblink.ledger.common.exception.ForbiddenException {@code IDT_TOKENIZATION_DISABLED}
   */
  void tokenize(String identityId, List<String> fields, Mode mode);

  /**
   * The plaintext of the named fields (keyed as named), or of every tokenized field (keyed by API
   * name) when {@code fields} is empty. Audit-logged with tenant, principal, identity and field
   * names, never the values (07 §8, §11).
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code IDT_FIELD_NOT_TOKENIZED}
   */
  Map<String, String> detokenize(String identityId, List<String> fields, String principal);

  /** The API names of the tokenized fields. */
  List<String> tokenizedFields(String identityId);
}
