package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.persistence.entity.LedgerEntity;
import com.jblink.ledger.persistence.specification.CompiledFilter;
import com.jblink.ledger.persistence.specification.FilterCompiler;
import com.jblink.ledger.persistence.specification.FilterSchemas;
import jakarta.persistence.EntityManager;
import java.util.Collection;
import java.util.List;
import org.hibernate.Session;
import org.hibernate.query.NativeQuery;
import org.springframework.stereotype.Repository;

/**
 * Filtered, paged ledger reads (05 §2, §13) as native SQL compiled from the ledgers whitelist
 * (ruling 1). Runs under RLS like every other ledger query, so only the bound tenant's rows exist.
 */
@Repository
public class LedgerQueryRepository {

  private static final String TABLE = "ledger.ledgers";

  private final EntityManager entityManager;

  public LedgerQueryRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** One page in the requested order. */
  public List<LedgerEntity> find(FilterQuery query) {
    CompiledFilter filter = FilterCompiler.compile(FilterSchemas.LEDGERS, query);
    NativeQuery<LedgerEntity> sql =
        session()
            .createNativeQuery(
                "SELECT * FROM "
                    + TABLE
                    + filter.whereClause()
                    + " ORDER BY "
                    + filter.orderBy()
                    + " LIMIT :limit OFFSET :offset",
                LedgerEntity.class);
    bind(sql, filter);
    sql.setParameter("limit", query.limit());
    sql.setParameter("offset", query.offset());
    return sql.getResultList();
  }

  /** How many rows match the filters, ignoring the page. */
  public long count(FilterQuery query) {
    CompiledFilter filter = FilterCompiler.compile(FilterSchemas.LEDGERS, query);
    NativeQuery<Long> sql =
        session()
            .createNativeQuery("SELECT count(*) FROM " + TABLE + filter.whereClause(), Long.class);
    bind(sql, filter);
    return sql.getSingleResult();
  }

  private Session session() {
    return entityManager.unwrap(Session.class);
  }

  /** Binds every compiled parameter; shared by the other filtered repositories. */
  static void bind(NativeQuery<?> sql, CompiledFilter filter) {
    filter
        .parameters()
        .forEach((name, value) -> {
          if (value instanceof Collection<?> values) {
            sql.setParameterList(name, values);
          } else {
            sql.setParameter(name, value);
          }
        });
  }
}
