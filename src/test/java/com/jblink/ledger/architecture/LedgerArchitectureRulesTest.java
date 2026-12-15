package com.jblink.ledger.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.EvaluationResult;
import org.junit.jupiter.api.Test;

/**
 * Proves each architecture rule actually catches a violation, using deliberately broken classes in
 * {@code com.jblink.ledger.archfixture} (test sources only).
 */
class LedgerArchitectureRulesTest {

  private static final String FIXTURE = "com.jblink.ledger.archfixture";
  private static final JavaClasses FIXTURES = new ClassFileImporter().importPackages(FIXTURE);
  private static final LedgerArchitectureRules RULES = new LedgerArchitectureRules(FIXTURE);

  @Test
  void layersMayUseOnlyTheLayersBelowThem() {
    assertViolation(RULES.layersFollowTheModuleOrder(), "SecurityUsingQueue");
    assertViolation(RULES.layersFollowTheModuleOrder(), "QueueUsingSecurity");
  }

  @Test
  void topLevelPackagesMustNotFormACycle() {
    assertViolation(RULES.topLevelPackagesAreFreeOfCycles(), "QueueUsingSecurity");
  }

  @Test
  void webMustNotDependOnPersistence() {
    assertViolation(RULES.webDoesNotDependOnPersistence(), "WebUsingEntity");
  }

  @Test
  void persistenceMustNotDependOnUpperLayers() {
    assertViolation(RULES.persistenceDependsOnlyOnCommon(), "LeakyPersistence");
  }

  @Test
  void serviceMustNotDependOnWebQueueSecurityOrIntegration() {
    assertViolation(RULES.serviceDoesNotDependOnUpperLayers(), "LeakyService");
  }

  @Test
  void commonMustNotDependOnOtherLedgerLayers() {
    assertViolation(RULES.commonDependsOnNoOtherLayer(), "CommonUsingService");
  }

  @Test
  void controllersNeverTouchRepositoriesOrEntities() {
    assertViolation(RULES.controllersDoNotUseRepositoriesOrEntities(), "LeakyController");
  }

  @Test
  void controllersNeverReturnEntities() {
    assertViolation(RULES.controllersDoNotReturnEntities(), "LeakyController.list()");
  }

  @Test
  void onlyServiceClassesAreTransactional() {
    assertViolation(RULES.onlyServicesAreTransactional(), "TransactionalConsumer.consume()");
  }

  @Test
  void domainIsFreeOfSpringJpaAndRedisson() {
    assertViolation(RULES.domainIsFrameworkFree(), "SpringAwareDomain");
  }

  @Test
  void moneyPathsHaveNoFloatingPoint() {
    EvaluationResult result = RULES.noFloatingPointInMoneyPaths().evaluate(FIXTURES);
    assertThat(result.hasViolation()).isTrue();
    assertThat(String.join("\n", result.getFailureReport().getDetails()))
        .contains("FakeEntity.amount")
        .contains("FloatDto")
        .contains("DoubleModel")
        .contains("FloatingService.fee(double)")
        .contains("FloatTask");
  }

  @Test
  void repositoriesAreOnlyUsedByServiceImplementations() {
    assertViolation(RULES.repositoriesOnlyUsedByServiceImpl(), "LeakyController");
  }

  @Test
  void noFieldInjection() {
    assertViolation(RULES.noFieldInjection(), "LeakyController.repository");
  }

  @Test
  void repositoriesAreOnlyCalledInsideATransaction() {
    EvaluationResult result = RULES.repositoriesOnlyCalledInsideTransactions().evaluate(FIXTURES);
    String report = String.join("\n", result.getFailureReport().getDetails());
    assertThat(report).contains("UntransactionalService.leaky()");
    assertThat(report).doesNotContain("UntransactionalService.fine()");
    assertThat(report).doesNotContain("TransactionalClassService");
  }

  @Test
  void errorsAreTranslatedByTheOneAdviceOnly() {
    assertViolation(RULES.singleErrorAdvice(), "StrayErrorAdvice");
  }

  private static void assertViolation(ArchRule rule, String offender) {
    EvaluationResult result = rule.evaluate(FIXTURES);
    assertThat(result.hasViolation()).as(rule.getDescription()).isTrue();
    assertThat(String.join("\n", result.getFailureReport().getDetails())).contains(offender);
  }
}
