package com.jblink.ledger.web.dto;

/**
 * The OpenAPI description of every {@code meta_data} property (jledger Q8, ticket 05, D-105.1):
 * Jblink stores no people, so products keep personal data themselves.
 */
public final class MetaDataDocs {

  /** The {@code @Schema} description shared by every {@code meta_data} property. */
  public static final String DESCRIPTION =
      "Free-form key-value data. Do not store PII in meta_data: names, emails, phone numbers,"
          + " national IDs and addresses stay in your product; keep only references such as your"
          + " own customer ID.";

  private MetaDataDocs() {}
}
