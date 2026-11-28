package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.Money;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code POST /{entity-id}/metadata} rules (05 §9, ID-4; Jblink {@code metadata.go}): the entity
 * type from the ID prefix, and the patch each type accepts.
 */
public final class MetadataEntities {

  /** The entities whose metadata can be updated so far. */
  public enum Type {
    TRANSACTION,
    LEDGER,
    BALANCE,
    IDENTITY
  }

  /**
   * A lower-case prefix, {@code _}, then 1 to 128 ID characters. A known prefix that is not wired
   * yet: {@code bulk_} (ticket 23).
   */
  private static final Pattern ID = Pattern.compile("([a-z]+)_([A-Za-z0-9][A-Za-z0-9_-]{0,127})");

  /** D-9, 03 §15: execution flags a metadata update must not replace or clear. */
  private static final List<String> SERVER_OWNED_TRANSACTION_KEYS =
      List.of(
          ServerOwnedFlags.ALLOW_OVERDRAFT,
          ServerOwnedFlags.OVERDRAFT_LIMIT,
          ServerOwnedFlags.INFLIGHT,
          ServerOwnedFlags.ATOMIC,
          ServerOwnedFlags.QUEUED_PARENT_TRANSACTION);

  private MetadataEntities() {}

  /**
   * The entity an ID names.
   *
   * @throws ValidationException {@code META_INVALID_ENTITY_ID} for a malformed ID, {@code
   *     META_UNSUPPORTED_ENTITY} for a prefix without metadata support
   */
  public static Type typeOf(String entityId) {
    Matcher m = ID.matcher(entityId);
    if (!m.matches()) {
      throw new ValidationException(
          ErrorCode.META_INVALID_ENTITY_ID, "invalid entity ID format: " + entityId);
    }
    return switch (m.group(1)) {
      case "txn" -> Type.TRANSACTION;
      case "ldg" -> Type.LEDGER;
      case "bln" -> Type.BALANCE;
      case "idt" -> Type.IDENTITY;
      default ->
          throw new ValidationException(
              ErrorCode.META_UNSUPPORTED_ENTITY, "unsupported entity type for ID: " + entityId);
    };
  }

  /**
   * A copy of {@code patch} ready to merge: transactions lose the server-owned flags, identities
   * the server-owned {@code tokenized_fields} (07 §8). The input is never modified.
   *
   * @throws ValidationException {@code GEN_VALIDATION_ERROR} for a number out of range
   */
  public static Map<String, Object> patchFor(Type type, Map<String, Object> patch) {
    checkNumbers(patch);
    Map<String, Object> copy = new LinkedHashMap<>(patch);
    if (type == Type.TRANSACTION) {
      SERVER_OWNED_TRANSACTION_KEYS.forEach(copy::remove);
      // Ticket 37: lineage keys are written by the lineage processor only.
      Lineage.stripServerOwned(copy);
    }
    if (type == Type.IDENTITY) {
      copy.remove(TokenizableField.META_KEY);
    }
    return copy;
  }

  private static void checkNumbers(Object value) {
    switch (value) {
      case BigDecimal d when !Money.isBounded(d) ->
          throw new ValidationException(
              ErrorCode.GEN_VALIDATION_ERROR, "meta_data contains a number out of range");
      case Map<?, ?> map ->
          map.values()
              .forEach(v -> {
                if (v != null) {
                  checkNumbers(v);
                }
              });
      case Collection<?> list ->
          list.forEach(v -> {
            if (v != null) {
              checkNumbers(v);
            }
          });
      default -> {}
    }
  }
}
