package com.jblink.ledger.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.CompositeArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.library.GeneralCodingRules;
import java.util.Set;

/**
 * The 10 §2 / §3 architecture rules (see Jblink-notes 00-architecture), parameterised by base
 * package so that {@link LedgerArchitectureRulesTest} can prove each rule against deliberate
 * violations.
 *
 * <p>Decisions recorded here: {@code @Transactional} is allowed in any {@code ..service..} package
 * (the application services in {@code service.impl}, plus service-like classes such as {@code
 * security.service}); repositories may be used only from {@code service.impl} and from persistence
 * itself.
 */
final class LedgerArchitectureRules {

  private static final Set<String> FLOATING_POINT =
      Set.of("double", "float", "java.lang.Double", "java.lang.Float");

  private final String base;

  LedgerArchitectureRules(String base) {
    this.base = base;
  }

  private String pkg(String layer) {
    return base + "." + layer + "..";
  }

  /**
   * ADR 0009: the layering the Gradle modules used to enforce, now that the ledger is one project.
   * Each layer may be used only by the layers listed for it (measured on 2026-12-15, when the
   * modules were merged). This is stricter than the old module graph: the queue never touches
   * persistence directly, and security never touches the queue. {@code app} (with {@code
   * LedgerApplication} in the base package) wires everything and is used by nothing.
   */
  ArchRule layersFollowTheModuleOrder() {
    return layeredArchitecture()
        .consideringOnlyDependenciesInLayers()
        .withOptionalLayers(true)
        .layer("common")
        .definedBy(pkg("common"))
        .layer("persistence")
        .definedBy(pkg("persistence"))
        .layer("service")
        .definedBy(pkg("service"))
        .layer("queue")
        .definedBy(pkg("queue"))
        .layer("security")
        .definedBy(pkg("security"))
        .layer("integration")
        .definedBy(pkg("integration"))
        .layer("web")
        .definedBy(pkg("web"))
        .layer("app")
        .definedBy(pkg("app"), base)
        .whereLayer("app")
        .mayNotBeAccessedByAnyLayer()
        .whereLayer("web")
        .mayOnlyBeAccessedByLayers("app")
        .whereLayer("integration")
        .mayOnlyBeAccessedByLayers("web", "app")
        .whereLayer("security")
        .mayOnlyBeAccessedByLayers("app")
        .whereLayer("queue")
        .mayOnlyBeAccessedByLayers("integration", "app")
        .whereLayer("service")
        .mayOnlyBeAccessedByLayers("queue", "security", "integration", "web", "app")
        .whereLayer("persistence")
        .mayOnlyBeAccessedByLayers("service")
        .because("the layers keep the old module order (ADR 0009, 10 §2)")
        .allowEmptyShould(true);
  }

  /** ADR 0009: no cycle between the top-level packages (Gradle modules could not have one). */
  ArchRule topLevelPackagesAreFreeOfCycles() {
    return slices().matching(base + ".(*)..").should().beFreeOfCycles().allowEmptyShould(true);
  }

  ArchRule webDoesNotDependOnPersistence() {
    return noClasses()
        .that()
        .resideInAPackage(pkg("web"))
        .should()
        .dependOnClassesThat()
        .resideInAPackage(pkg("persistence"))
        .because("web talks to services only (10 §2: web -> service -> persistence -> common)")
        .allowEmptyShould(true);
  }

  ArchRule persistenceDependsOnlyOnCommon() {
    return noClasses()
        .that()
        .resideInAPackage(pkg("persistence"))
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            pkg("service"), pkg("web"), pkg("queue"), pkg("security"), pkg("integration"))
        .allowEmptyShould(true);
  }

  ArchRule serviceDoesNotDependOnUpperLayers() {
    return noClasses()
        .that()
        .resideInAPackage(pkg("service"))
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(pkg("web"), pkg("queue"), pkg("security"), pkg("integration"))
        .allowEmptyShould(true);
  }

  ArchRule commonDependsOnNoOtherLayer() {
    return noClasses()
        .that()
        .resideInAPackage(pkg("common"))
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            pkg("persistence"),
            pkg("service"),
            pkg("web"),
            pkg("queue"),
            pkg("security"),
            pkg("integration"),
            pkg("app"),
            "org.springframework..",
            "jakarta.persistence..",
            "org.hibernate..",
            "org.redisson..")
        .allowEmptyShould(true);
  }

  ArchRule controllersDoNotUseRepositoriesOrEntities() {
    return noClasses()
        .that()
        .resideInAPackage(pkg("web.controller"))
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(pkg("persistence.repository"), pkg("persistence.entity"))
        .allowEmptyShould(true);
  }

  ArchRule controllersDoNotReturnEntities() {
    return noMethods()
        .that()
        .areDeclaredInClassesThat()
        .resideInAPackage(pkg("web.controller"))
        .and()
        .arePublic()
        .should(returnATypeIn(base + ".persistence.entity"))
        .allowEmptyShould(true);
  }

  ArchRule onlyServicesAreTransactional() {
    String servicePackages = base + "..service..";
    return CompositeArchRule.of(
            noClasses()
                .that()
                .resideOutsideOfPackage(servicePackages)
                .should()
                .beAnnotatedWith("org.springframework.transaction.annotation.Transactional")
                .orShould()
                .beAnnotatedWith("jakarta.transaction.Transactional")
                .allowEmptyShould(true))
        .and(
            noMethods()
                .that()
                .areDeclaredInClassesThat()
                .resideOutsideOfPackage(servicePackages)
                .should()
                .beAnnotatedWith("org.springframework.transaction.annotation.Transactional")
                .orShould()
                .beAnnotatedWith("jakarta.transaction.Transactional")
                .allowEmptyShould(true))
        .because("the transaction boundary is the application service (10 §3)");
  }

  ArchRule domainIsFrameworkFree() {
    return noClasses()
        .that()
        .resideInAPackage(pkg("service.domain"))
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "org.springframework..", "jakarta.persistence..", "org.hibernate..", "org.redisson..")
        .allowEmptyShould(true);
  }

  /**
   * AM-6, 10 §3: no {@code double}/{@code float} member in the money paths: the domain, the service
   * models and implementations, common util ({@code Money}), entities, the queue and the DTOs.
   * Metric gauges live in {@code service.metrics} and are outside it.
   */
  ArchRule noFloatingPointInMoneyPaths() {
    return com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes()
        .that()
        .resideInAnyPackage(
            pkg("service.domain"),
            pkg("service.model"),
            pkg("service.impl"),
            pkg("common.util"),
            pkg("persistence.entity"),
            pkg("queue"),
            pkg("web.dto"))
        .should(haveNoFloatingPointMembers())
        .because("money is BigInteger minor units / BigDecimal input, never double (AM-6, 10 §3)")
        .allowEmptyShould(true);
  }

  ArchRule repositoriesOnlyUsedByServiceImpl() {
    return noClasses()
        .that()
        .resideOutsideOfPackages(pkg("service.impl"), pkg("persistence"))
        .should()
        .dependOnClassesThat()
        .resideInAPackage(pkg("persistence.repository"))
        .because("ledger tables are touched only inside a service transaction (07 §2)")
        .allowEmptyShould(true);
  }

  /**
   * 07 §2: ledger tables are touched only inside a Spring transaction, which is what binds {@code
   * app.actor} for the audit trail (ADR 0005). Every method of a {@code service.impl} class that
   * calls a repository must be {@code @Transactional}, directly or through its class.
   */
  ArchRule repositoriesOnlyCalledInsideTransactions() {
    return com.tngtech.archunit.lang.syntax.ArchRuleDefinition.codeUnits()
        .that()
        .areDeclaredInClassesThat()
        .resideInAPackage(pkg("service.impl"))
        .should(callRepositoriesOnlyWhenTransactional(base + ".persistence.repository"))
        .because("app.actor is bound at the start of each transaction (07 §2)")
        .allowEmptyShould(true);
  }

  /**
   * 06 §2 / 00-architecture: failures are translated by one {@code @RestControllerAdvice}, {@code
   * web.advice.LedgerExceptionHandler}.
   */
  ArchRule singleErrorAdvice() {
    return com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes()
        .that()
        .areAnnotatedWith("org.springframework.web.bind.annotation.RestControllerAdvice")
        .or()
        .areAnnotatedWith("org.springframework.web.bind.annotation.ControllerAdvice")
        .should()
        .haveFullyQualifiedName(base + ".web.advice.LedgerExceptionHandler")
        .because("errors go through the one advice in web.advice (06 §2)")
        .allowEmptyShould(true);
  }

  ArchRule noFieldInjection() {
    return GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION.allowEmptyShould(true);
  }

  /**
   * Repository types that read no ledger rows, so need no transaction: the database health probe,
   * the event-partition DDL, the CDC replication-slot query, and the plain row record of the shard
   * repository (its accessors, not queries).
   */
  private static final java.util.Set<String> NO_LEDGER_ROWS =
      java.util.Set.of(
          "DatabaseHealthRepository",
          "LedgerEventPartitionRepository",
          "CdcSlotRepository",
          "ShardRow");

  private static ArchCondition<JavaCodeUnit> callRepositoriesOnlyWhenTransactional(
      String repositoryPackage) {
    return new ArchCondition<>("call repositories only inside @Transactional") {
      @Override
      public void check(JavaCodeUnit unit, ConditionEvents events) {
        if (!unit.isMethod()) {
          return;
        }
        boolean callsRepository =
            unit.getMethodCallsFromSelf().stream()
                .anyMatch(call ->
                    call.getTargetOwner().getPackageName().startsWith(repositoryPackage)
                        && !NO_LEDGER_ROWS.contains(call.getTargetOwner().getSimpleName()));
        if (!callsRepository) {
          return;
        }
        boolean transactional =
            isTransactional(unit.getOwner().getAnnotations())
                || isTransactional(unit.getAnnotations());
        events.add(
            new SimpleConditionEvent(
                unit,
                transactional,
                unit.getFullName() + " calls a repository outside @Transactional"));
      }
    };
  }

  private static boolean isTransactional(
      Set<? extends com.tngtech.archunit.core.domain.JavaAnnotation<?>> annotations) {
    return annotations.stream()
        .map(a -> a.getRawType().getName())
        .anyMatch(n ->
            n.equals("org.springframework.transaction.annotation.Transactional")
                || n.equals("jakarta.transaction.Transactional"));
  }

  private static ArchCondition<JavaMethod> returnATypeIn(String packageName) {
    return new ArchCondition<>("return a type in " + packageName) {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        boolean returnsEntity =
            method.getReturnType().getAllInvolvedRawTypes().stream()
                .anyMatch(t -> t.getPackageName().startsWith(packageName));
        events.add(
            new SimpleConditionEvent(
                method,
                returnsEntity,
                method.getFullName() + " returns " + method.getReturnType().getName()));
      }
    };
  }

  private static ArchCondition<JavaClass> haveNoFloatingPointMembers() {
    return new ArchCondition<>("have no double/float fields, parameters or return types") {
      @Override
      public void check(JavaClass clazz, ConditionEvents events) {
        for (JavaField field : clazz.getFields()) {
          if (FLOATING_POINT.contains(field.getRawType().getName())) {
            events.add(
                SimpleConditionEvent.violated(field, field.getFullName() + " is floating point"));
          }
        }
        for (JavaCodeUnit unit : clazz.getCodeUnits()) {
          if (FLOATING_POINT.contains(unit.getRawReturnType().getName())) {
            events.add(
                SimpleConditionEvent.violated(
                    unit, unit.getFullName() + " returns floating point"));
          }
          unit.getRawParameterTypes().stream()
              .filter(p -> FLOATING_POINT.contains(p.getName()))
              .findAny()
              .ifPresent(p ->
                  events.add(
                      SimpleConditionEvent.violated(
                          unit, unit.getFullName() + " takes a floating-point parameter")));
        }
      }
    };
  }
}
