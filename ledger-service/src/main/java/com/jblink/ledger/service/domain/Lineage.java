package com.jblink.ledger.service.domain;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Fund-lineage names (08 §6, D-15; Blnk {@code lineage.go}, {@code lineage_credit.go}, {@code
 * lineage_debit.go}): metadata keys, the derived transactions' references, the general-ledger
 * indicators of the shadow and aggregate balances, and which kind of lineage work a transaction
 * needs.
 *
 * <p>Unlike Blnk, the indicators name the identity by its id, never by the person's name (PII).
 */
public final class Lineage {

  /** The transaction metadata key naming the funding provider of a credit. */
  public static final String PROVIDER_KEY = "BLNK_LINEAGE_PROVIDER";

  /** The original transaction's metadata key recording a debit's allocation. */
  public static final String FUND_ALLOCATION_KEY = "BLNK_FUND_ALLOCATION";

  /** Derived transactions' metadata: the original transaction id (indexed). */
  public static final String SHADOW_FOR_KEY = "_shadow_for";

  public static final String PROVIDER_META_KEY = "_provider";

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
   * Blnk {@code PrepareLineageOutbox}: a credit when a provider is named and the destination is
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

  /** The provider named in {@code metaData}, or {@code null} when none (or not a string). */
  public static @Nullable String provider(Map<String, Object> metaData) {
    return metaData.get(PROVIDER_KEY) instanceof String s && !s.isBlank() ? s : null;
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
}
