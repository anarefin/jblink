package com.jblink.ledger.persistence.config;

import com.jblink.ledger.common.actor.ActorContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.TransactionDefinition;

/**
 * The application's transaction manager: the first statement of every Spring-managed transaction is
 * {@code SELECT set_config('app.actor', <actor>, true)}, transaction-local, so the metadata history
 * trigger (jledger 06) records who made a change. With no actor bound in {@link ActorContext} the
 * setting is {@code ''} and the trigger records the database role instead; a value never leaks from
 * an earlier transaction on the same pooled connection.
 */
public class ActorBindingJpaTransactionManager extends JpaTransactionManager {

  static final String BIND_ACTOR = "SELECT set_config('app.actor', ?1, true)";

  public ActorBindingJpaTransactionManager(EntityManagerFactory emf) {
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
    em.createNativeQuery(BIND_ACTOR)
        .setParameter(1, ActorContext.current().orElse(""))
        .getSingleResult();
  }
}
