package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.persistence.entity.IdentityEntity;
import com.jblink.ledger.persistence.specification.CompiledFilter;
import com.jblink.ledger.persistence.specification.FilterCompiler;
import com.jblink.ledger.persistence.specification.FilterSchemas;
import jakarta.persistence.EntityManager;
import java.util.List;
import org.hibernate.Session;
import org.hibernate.query.NativeQuery;
import org.springframework.stereotype.Repository;

/**
 * Filtered, paged identity reads (05 §7, §13) as native SQL compiled from the identities whitelist
 * (ruling 1). Runs under RLS like every other identity query, so only the bound tenant's rows
 * exist.
 */
@Repository
public class IdentityQueryRepository {

  private static final String TABLE = "ledger.identity";

  private final EntityManager entityManager;

  public IdentityQueryRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** One page in the requested order. */
  public List<IdentityEntity> find(FilterQuery query) {
    CompiledFilter filter = FilterCompiler.compile(FilterSchemas.IDENTITIES, query);
    NativeQuery<IdentityEntity> sql =
        session()
            .createNativeQuery(
                "SELECT * FROM "
                    + TABLE
                    + filter.whereClause()
                    + " ORDER BY "
                    + filter.orderBy()
                    + " LIMIT :limit OFFSET :offset",
                IdentityEntity.class);
    LedgerQueryRepository.bind(sql, filter);
    sql.setParameter("limit", query.limit());
    sql.setParameter("offset", query.offset());
    return sql.getResultList();
  }

  /** How many rows match the filters, ignoring the page. */
  public long count(FilterQuery query) {
    CompiledFilter filter = FilterCompiler.compile(FilterSchemas.IDENTITIES, query);
    NativeQuery<Long> sql =
        session()
            .createNativeQuery("SELECT count(*) FROM " + TABLE + filter.whereClause(), Long.class);
    LedgerQueryRepository.bind(sql, filter);
    return sql.getSingleResult();
  }

  private Session session() {
    return entityManager.unwrap(Session.class);
  }
}
