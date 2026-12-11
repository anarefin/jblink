package com.jblink.ledger.persistence.config;

import com.jblink.ledger.common.tenant.ActorContext;
import com.jblink.ledger.common.tenant.TenantContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.TransactionDefinition;

/**
 * The application's transaction manager (07 §2, 02 §3): the first statement of every Spring-managed
 * transaction is {@code SELECT set_config('app.tenant_id', <tenant>, true)}, transaction-local, so
 * row-level security sees the tenant bound in {@link TenantContext}. With no tenant bound the
 * setting is {@code ''}, which matches no row (fail closed), and a value can never leak from an
 * earlier transaction on the same pooled connection. The same statement sets {@code app.actor} from
 * {@link ActorContext} (jledger 06), which the metadata history trigger records.
 */
public class TenantBindingJpaTransactionManager extends JpaTransactionManager {

  static final String BIND_TENANT =
      "SELECT set_config('app.tenant_id', ?1, true), set_config('app.actor', ?2, true)";

  public TenantBindingJpaTransactionManager(EntityManagerFactory emf) {
    super(emf);
  }

  @Override
  protected void doBegin(Object transaction, TransactionDefinition definition) {
    super.doBegin(transaction, definition);
    EntityManager em =
        EntityManagerFactoryUtils.getTransactionalEntityManager(obtainEntityManagerFactory());
    if (em == null) {
      throw new IllegalStateException("no transactional EntityManager after begin");
    }
    em.createNativeQuery(BIND_TENANT)
        .setParameter(1, TenantContext.current().orElse(""))
        .setParameter(2, ActorContext.current().orElse(""))
        .getSingleResult();
  }
}
