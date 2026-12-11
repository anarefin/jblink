package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.specification.CompiledFilter;
import com.jblink.ledger.persistence.specification.FilterCompiler;
import com.jblink.ledger.persistence.specification.FilterSchemas;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.Session;
import org.hibernate.query.NativeQuery;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * Filtered, paged transaction reads (05 §5, §13) as native SQL compiled from the transactions
 * whitelist (ruling 1), under RLS like every transaction query.
 *
 * <p>Jledger 15 (D-115.2): the shard rebalancer's internal transfers (source = destination,
 * reference {@value #INTERNAL_PREFIX}...) are left out unless the query names them: a filter on
 * {@code reference} whose operand starts with {@value #INTERNAL_PREFIX} (for example {@code
 * reference like internal.rebalance.%}). They stay readable by id and by reference, and in the
 * journal and the hash chain.
 */
@Repository
public class TransactionQueryRepository {

  private static final String TABLE = "ledger.transactions";

  /** The reference prefix of the rebalancer's internal transfers. */
  public static final String INTERNAL_PREFIX = "internal.rebalance.";

  static final String NOT_INTERNAL =
      "(source IS DISTINCT FROM destination OR reference NOT LIKE 'internal.rebalance.%')";

  private final EntityManager entityManager;

  public TransactionQueryRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** One page in the requested order. */
  public List<TransactionEntity> find(FilterQuery query) {
    CompiledFilter filter = FilterCompiler.compile(FilterSchemas.TRANSACTIONS, query);
    NativeQuery<TransactionEntity> sql =
        session()
            .createNativeQuery(
                "SELECT * FROM "
                    + TABLE
                    + where(filter, query)
                    + " ORDER BY "
                    + filter.orderBy()
                    + " LIMIT :limit OFFSET :offset",
                TransactionEntity.class);
    LedgerQueryRepository.bind(sql, filter);
    sql.setParameter("limit", query.limit());
    sql.setParameter("offset", query.offset());
    return sql.getResultList();
  }

  /** How many rows match the filters, ignoring the page. */
  public long count(FilterQuery query) {
    CompiledFilter filter = FilterCompiler.compile(FilterSchemas.TRANSACTIONS, query);
    NativeQuery<Long> sql =
        session()
            .createNativeQuery("SELECT count(*) FROM " + TABLE + where(filter, query), Long.class);
    LedgerQueryRepository.bind(sql, filter);
    return sql.getSingleResult();
  }

  /** The compiled filters, without internal transfers unless {@link #namesInternal}. */
  static String where(CompiledFilter filter, FilterQuery query) {
    if (namesInternal(query)) {
      return filter.whereClause();
    }
    return filter.where().isEmpty()
        ? " WHERE " + NOT_INTERNAL
        : " WHERE (" + filter.where() + ") AND " + NOT_INTERNAL;
  }

  /** Whether a {@code reference} filter's operand starts with {@value #INTERNAL_PREFIX}. */
  static boolean namesInternal(FilterQuery query) {
    for (FilterCondition c : query.filters()) {
      if (!"reference".equals(c.field())) {
        continue;
      }
      List<@Nullable Object> operands = new ArrayList<>(c.values());
      operands.add(c.value());
      for (Object o : operands) {
        if (o instanceof String s && s.startsWith(INTERNAL_PREFIX)) {
          return true;
        }
      }
    }
    return false;
  }

  private Session session() {
    return entityManager.unwrap(Session.class);
  }
}
