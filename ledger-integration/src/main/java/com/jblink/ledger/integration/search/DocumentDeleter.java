package com.jblink.ledger.integration.search;

/** Removes a document whose row is gone from Postgres (for example a deleted identity). */
@FunctionalInterface
public interface DocumentDeleter {

  /**
   * Deletes {@code id} from {@code collection}, only if it belongs to {@code tenantId}; a document
   * that does not exist is not an error.
   *
   * @throws TypesenseException when the request fails
   */
  void deleteForTenant(String collection, String id, String tenantId);
}
