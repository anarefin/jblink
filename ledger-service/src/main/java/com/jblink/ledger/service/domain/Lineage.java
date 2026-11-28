package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Fund-lineage names (08 §6, D-15; Jblink {@code lineage.go}, {@code lineage_credit.go}, {@code
 * lineage_debit.go}): metadata keys, the derived transactions' references, the general-ledger
 * indicators of the shadow and aggregate balances, and which kind of lineage work a transaction
 * needs.
 *
 * <p>Unlike Jblink, the indicators name the identity by its id, never by the person's name (PII).
 */
public final class Lineage {

  /** The transaction metadata key naming the funding provider of a credit. */
  public static final String PROVIDER_KEY = "JBLINK_LINEAGE_PROVIDER";

  /** The original transaction's metadata key recording a debit's allocation. */
  public static final String FUND_ALLOCATION_KEY = "JBLINK_FUND_ALLOCATION";

  /** Derived transactions' metadata: the original transaction id (indexed). */
  public static final String SHADOW_FOR_KEY = "_shadow_for";

  public static final String PROVIDER_META_KEY = "_provider";

  /**
   * Metadata only the lineage processor writes: dropped from a client's create and metadata update
   * (like {@code QUEUED_PARENT_TRANSACTION}), so no client row can pose as a lineage step or forge
   * an allocation. Keys starting with {@value #LINEAGE_KEY_PREFIX} are reserved as well.
   */
  public static final List<String> SERVER_OWNED_KEYS =
      List.of(
          FUND_ALLOCATION_KEY,
          SHADOW_FOR_KEY,
          PROVIDER_META_KEY,
          "_identity_id",
          "_main_balance",
          "_from_balance",
          "_allocation");

  public static final String LINEAGE_KEY_PREFIX = "_lineage";

  /** Provider names become references and indicators, so they are short and plain. */
  public static final Pattern PROVIDER_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");

  /** What lineage work a transaction needs ({@code lineage_type} of the outbox event). */
  public enum Type {
    CREDIT("credit"),
    DEBIT("debit"),
    BOTH("both");

    private final String wire;

    Type(String wire) {
      this.wire = wire;
    }

    public String wire() {
      return wire;
    }

    public static Type fromWire(String value) {
      for (Type t : values()) {
        if (t.wire.equals(value)) {
          return t;
        }
      }
      throw new IllegalArgumentException("unknown lineage_type " + value);
    }

    public boolean credits() {
      return this != DEBIT;
    }

    public boolean debits() {
      return this != CREDIT;
    }
  }

  private Lineage() {}

  /**
   * Jblink {@code PrepareLineageOutbox}: a credit when a provider is named and the destination is
   * tracked, a debit when the source is tracked, both when both hold; {@code null} when neither.
   */
  public static @Nullable Type typeOf(
      @Nullable String provider, boolean sourceTracked, boolean destinationTracked) {
    boolean credit = provider != null && destinationTracked;
    if (credit && sourceTracked) {
      return Type.BOTH;
    }
    if (credit) {
      return Type.CREDIT;
    }
    return sourceTracked ? Type.DEBIT : null;
  }

  /**
   * The provider named in {@code metaData}, or {@code null} when none (or not a valid name; {@link
   * #checkProvider} refuses those at create).
   */
  public static @Nullable String provider(Map<String, Object> metaData) {
    return metaData.get(PROVIDER_KEY) instanceof String s && PROVIDER_NAME.matcher(s).matches()
        ? s
        : null;
  }

  /**
   * Refuses a {@code JBLINK_LINEAGE_PROVIDER} that is not a string matching {@link #PROVIDER_NAME}.
   *
   * @throws ValidationException {@code TXN_VALIDATION_ERROR}
   */
  public static void checkProvider(Map<String, Object> metaData) {
    if (metaData.containsKey(PROVIDER_KEY)
        && !(metaData.get(PROVIDER_KEY) instanceof String s
            && PROVIDER_NAME.matcher(s).matches())) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR,
          PROVIDER_KEY
              + " must be 1 to 64 letters, digits, '_' or '-', starting with a letter or"
              + " digit");
    }
  }

  /**
   * Removes the {@linkplain #SERVER_OWNED_KEYS server-owned lineage keys} from {@code metaData}.
   */
  public static void stripServerOwned(Map<String, Object> metaData) {
    SERVER_OWNED_KEYS.forEach(metaData::remove);
    metaData.keySet().removeIf(k -> k.startsWith(LINEAGE_KEY_PREFIX));
  }

  public static String shadowIndicator(String provider, String identityId) {
    return "@" + provider + "_" + identityId + "_lineage";
  }

  public static String aggregateIndicator(String identityId) {
    return "@" + identityId + "_lineage";
  }

  public static String shadowReference(String reference, String provider) {
    return reference + "_shadow_" + provider;
  }

  public static String releaseReference(String reference, String provider) {
    return reference + "_release_" + provider;
  }

  public static String receiveReference(String reference, String provider) {
    return reference + "_receive_" + provider;
  }

  /** Ticket 38: {@code lineage_type} of the work that follows an inflight parent's commit. */
  public static final String SHADOW_COMMIT = "shadow_commit";

  /** Ticket 38: {@code lineage_type} of the work that follows an inflight parent's void. */
  public static final String SHADOW_VOID = "shadow_void";

  /** Ticket 38: shadow work, as opposed to the credit / debit work of {@link Type}. */
  public static boolean isShadowWork(String lineageType) {
    return SHADOW_COMMIT.equals(lineageType) || SHADOW_VOID.equals(lineageType);
  }

  /**
   * The work id {@code <parent>_<commitId>_<type>} of one commit or void of an inflight parent (08
   * §6): the outbox dedup key, so each commit is followed once.
   */
  public static String shadowWorkId(String parentId, String actionId, String lineageType) {
    return parentId + "_" + actionId + "_" + lineageType;
  }

  /**
   * The reference of the child that commits or voids {@code shadowId} as part of the parent's
   * action {@code actionId} (Jblink {@code shadowCommitReference}): a repeat finds it taken.
   */
  public static String shadowActionReference(String actionId, String shadowId) {
    return actionId + "_" + shadowId;
  }

  /**
   * Jblink {@code inflightTransactionNeedsShadowWork}: whether a settled inflight leg has shadows
   * to follow it. A shadow itself never has (its metadata names a {@code _lineage_type}).
   */
  public static boolean needsShadowWork(
      Map<String, Object> metaData, boolean sourceTracked, boolean destinationTracked) {
    if (metaData.containsKey("_lineage_type")) {
      return false;
    }
    return typeOf(provider(metaData), sourceTracked, destinationTracked) != null;
  }
}
