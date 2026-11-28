package com.jblink.ledger.service;

import java.util.Map;

/**
 * Tenant-scoped full-text search over the Typesense collections (05 §10, 07 §3, 08 §4), a port of
 * Jblink {@code search.go}. Every query runs for the bound tenant only: its {@code filter_by} is
 * combined with {@code tenant_id:=<tenant>} and it is sent with a scoped search key that embeds the
 * same filter, so no client expression can widen it.
 */
public interface SearchService {

  /** Whether {@code ledger.search.typesense.url} is set; when not, searching is unavailable. */
  boolean enabled();

  /**
   * One search of {@code collection} with Typesense search parameters ({@code q}, {@code query_by},
   * {@code filter_by}, ...). Returns Typesense's response JSON as it came.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code SRCH_QUERY_INVALID} for
   *     an unknown collection or parameters Typesense refuses
   * @throws com.jblink.ledger.common.exception.InternalErrorException {@code SRCH_FAILED} when
   *     Typesense fails
   */
  String search(String collection, Map<String, Object> parameters);

  /**
   * A Typesense multi-search: {@code body} holds {@code searches}, each naming its {@code
   * collection}. Returns Typesense's response JSON as it came.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code SRCH_QUERY_INVALID}
   * @throws com.jblink.ledger.common.exception.InternalErrorException {@code SRCH_FAILED}
   */
  String multiSearch(Map<String, Object> body);
}
