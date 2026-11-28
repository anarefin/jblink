package com.jblink.ledger.integration.search;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import org.jspecify.annotations.Nullable;

/**
 * Binds a client's Typesense {@code filter_by} to the caller's tenant (05 §10, 07 §3): {@code
 * tenant_id:=`<tenant>` && (<client filter>)}. The client expression stays inside its own
 * parentheses, so an {@code ||} or a {@code tenant_id} filter of its own can only narrow the
 * result. An expression whose parentheses or backticks do not balance could close the group early
 * and is refused. The scoped search key embeds the tenant filter as well, so Typesense enforces it
 * even if this check were bypassed.
 */
final class TenantFilter {

  static final String FIELD = "tenant_id";

  private TenantFilter() {}

  /** The tenant-only filter. */
  static String of(String tenantId) {
    return FIELD + ":=`" + tenantId + "`";
  }

  /**
   * {@code clientFilter} restricted to {@code tenantId}.
   *
   * @throws ValidationException {@code SRCH_QUERY_INVALID} for an unbalanced expression
   */
  static String combine(String tenantId, @Nullable String clientFilter) {
    if (clientFilter == null || clientFilter.isBlank()) {
      return of(tenantId);
    }
    checkBalanced(clientFilter);
    return of(tenantId) + " && (" + clientFilter + ")";
  }

  private static void checkBalanced(String filter) {
    int depth = 0;
    boolean quoted = false;
    for (int i = 0; i < filter.length(); i++) {
      char c = filter.charAt(i);
      if (c == '`') {
        quoted = !quoted;
      } else if (!quoted && c == '(') {
        depth++;
      } else if (!quoted && c == ')') {
        if (--depth < 0) {
          throw invalid();
        }
      }
    }
    if (depth != 0 || quoted) {
      throw invalid();
    }
  }

  private static ValidationException invalid() {
    return new ValidationException(
        ErrorCode.SRCH_QUERY_INVALID, "filter_by has unbalanced parentheses or backticks");
  }
}
