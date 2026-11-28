package com.jblink.ledger.persistence.specification;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A compiled filter: SQL fragments built only from whitelisted column names and fixed keywords, and
 * the named parameters ({@code :p1}, {@code :p2}, …) that carry every caller-supplied value.
 *
 * @param where the condition without {@code WHERE}, or empty for no condition
 * @param orderBy the ordering without {@code ORDER BY}, always ending in the tie-breaker column
 */
public record CompiledFilter(String where, String orderBy, Map<String, Object> parameters) {

  public CompiledFilter {
    parameters = Collections.unmodifiableMap(new LinkedHashMap<>(parameters));
  }

  /** {@code " WHERE …"}, or empty. */
  public String whereClause() {
    return where.isEmpty() ? "" : " WHERE " + where;
  }
}
