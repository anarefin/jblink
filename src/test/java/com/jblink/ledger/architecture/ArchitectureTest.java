package com.jblink.ledger.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Enforces the 10 §2 / §3 and ADR 0009 layering rules on the production classes. */
@AnalyzeClasses(
    packages = "com.jblink.ledger",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  private static final LedgerArchitectureRules RULES =
      new LedgerArchitectureRules("com.jblink.ledger");

  @ArchTest static final ArchRule layersFollowTheModuleOrder = RULES.layersFollowTheModuleOrder();

  @ArchTest
  static final ArchRule topLevelPackagesAreFreeOfCycles = RULES.topLevelPackagesAreFreeOfCycles();

  @ArchTest
  static final ArchRule webDoesNotDependOnPersistence = RULES.webDoesNotDependOnPersistence();

  @ArchTest
  static final ArchRule persistenceDependsOnlyOnCommon = RULES.persistenceDependsOnlyOnCommon();

  @ArchTest
  static final ArchRule serviceDoesNotDependOnUpperLayers =
      RULES.serviceDoesNotDependOnUpperLayers();

  @ArchTest static final ArchRule commonDependsOnNoOtherLayer = RULES.commonDependsOnNoOtherLayer();

  @ArchTest
  static final ArchRule controllersDoNotUseRepositoriesOrEntities =
      RULES.controllersDoNotUseRepositoriesOrEntities();

  @ArchTest
  static final ArchRule controllersDoNotReturnEntities = RULES.controllersDoNotReturnEntities();

  @ArchTest
  static final ArchRule onlyServicesAreTransactional = RULES.onlyServicesAreTransactional();

  @ArchTest static final ArchRule domainIsFrameworkFree = RULES.domainIsFrameworkFree();

  @ArchTest static final ArchRule noFloatingPointInMoneyPaths = RULES.noFloatingPointInMoneyPaths();

  @ArchTest
  static final ArchRule repositoriesOnlyUsedByServiceImpl =
      RULES.repositoriesOnlyUsedByServiceImpl();

  @ArchTest
  static final ArchRule repositoriesOnlyCalledInsideTransactions =
      RULES.repositoriesOnlyCalledInsideTransactions();

  @ArchTest static final ArchRule noFieldInjection = RULES.noFieldInjection();

  @ArchTest static final ArchRule singleErrorAdvice = RULES.singleErrorAdvice();
}
