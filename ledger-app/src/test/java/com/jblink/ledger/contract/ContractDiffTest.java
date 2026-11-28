package com.jblink.ledger.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.contract.ApiContract.Operation;
import com.jblink.ledger.contract.ApiContract.SchemaShape;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The contract diff (05 API-10, 10 §1) on small hand-made contracts. */
class ContractDiffTest {

  static final Operation CREATE_LEDGER =
      new Operation(
          List.of("201"),
          true,
          false,
          "#CreateLedgerRequest",
          Map.of("201", "#Ledger"),
          false,
          null);

  static final SchemaShape LEDGER =
      new SchemaShape(
          Map.of("ledger_id", "string", "name", "string", "created_at", "string:date-time"),
          List.of("ledger_id", "name", "created_at"));

  static final SchemaShape CREATE_REQUEST = new SchemaShape(Map.of("name", "string"), List.of());

  static ApiContract baseline() {
    return new ApiContract(
        Map.of("POST /ledgers", CREATE_LEDGER),
        Map.of("Ledger", LEDGER, "CreateLedgerRequest", CREATE_REQUEST));
  }

  @Test
  void identicalContractsAgree() {
    ContractDiff.Result result = ContractDiff.diff(baseline(), baseline());

    assertThat(result.problems()).isEmpty();
    assertThat(result.pending()).isEmpty();
  }

  @Test
  void aRenamedFieldFails() {
    Map<String, String> renamed = new HashMap<>(LEDGER.properties());
    renamed.remove("name");
    renamed.put("ledger_name", "string");
    ApiContract generated =
        new ApiContract(
            baseline().operations(),
            Map.of(
                "Ledger",
                new SchemaShape(renamed, List.of("ledger_id", "created_at")),
                "CreateLedgerRequest",
                CREATE_REQUEST));

    assertThat(ContractDiff.diff(baseline(), generated).problems())
        .anySatisfy(p -> assertThat(p).contains("Ledger.name").contains("missing"))
        .anySatisfy(p -> assertThat(p).contains("Ledger.ledger_name").contains("not in the"));
  }

  @Test
  void aRetypedFieldFails() {
    Map<String, String> retyped = new HashMap<>(LEDGER.properties());
    retyped.put("created_at", "integer:int64");
    ApiContract generated = withLedger(new SchemaShape(retyped, LEDGER.required()));

    assertThat(ContractDiff.diff(baseline(), generated).problems())
        .singleElement()
        .asString()
        .contains("Ledger.created_at")
        .contains("string:date-time")
        .contains("integer:int64");
  }

  @Test
  void aNewlyRequiredFieldFails() {
    SchemaShape request = new SchemaShape(Map.of("name", "string"), List.of("name"));
    ApiContract generated =
        new ApiContract(
            baseline().operations(), Map.of("Ledger", LEDGER, "CreateLedgerRequest", request));

    assertThat(ContractDiff.diff(baseline(), generated).problems())
        .singleElement()
        .asString()
        .contains("CreateLedgerRequest.name")
        .contains("newly required");
  }

  @Test
  void aChangedStatusCodeFails() {
    Operation ok =
        new Operation(
            List.of("200"),
            true,
            false,
            "#CreateLedgerRequest",
            Map.of("200", "#Ledger"),
            false,
            null);
    ApiContract generated = new ApiContract(Map.of("POST /ledgers", ok), baseline().schemas());

    assertThat(ContractDiff.diff(baseline(), generated).problems())
        .anySatisfy(
            p -> assertThat(p).contains("POST /ledgers").contains("[201]").contains("[200]"));
  }

  @Test
  void aMissingOrExtraOperationFails() {
    Operation get =
        new Operation(List.of("200"), true, false, null, Map.of("200", "#Ledger"), false, null);
    ApiContract generated = new ApiContract(Map.of("GET /ledgers/{id}", get), baseline().schemas());

    assertThat(ContractDiff.diff(baseline(), generated).problems())
        .anySatisfy(p -> assertThat(p).contains("POST /ledgers").contains("missing"))
        .anySatisfy(p -> assertThat(p).contains("GET /ledgers/{id}").contains("not in the"));
  }

  @Test
  void aPendingEndpointIsReportedNotFailed() {
    Operation lineage = new Operation(List.of("200"), true, false, null, Map.of(), true, "38");
    ApiContract base =
        new ApiContract(
            Map.of("POST /ledgers", CREATE_LEDGER, "GET /balances/{id}/lineage", lineage),
            baseline().schemas());

    ContractDiff.Result result = ContractDiff.diff(base, baseline());

    assertThat(result.problems()).isEmpty();
    assertThat(result.pending()).containsExactly("GET /balances/{id}/lineage (ticket 38)");
  }

  @Test
  void aPendingEndpointThatLandsIsCheckedForItsStatusButNotItsNewSchemas() {
    Operation lineage = new Operation(List.of("200"), true, false, null, Map.of(), true, "38");
    ApiContract base =
        new ApiContract(
            Map.of("POST /ledgers", CREATE_LEDGER, "GET /balances/{id}/lineage", lineage),
            baseline().schemas());
    Operation landed =
        new Operation(
            List.of("200"), true, false, null, Map.of("200", "#LineageResponse"), false, null);
    Map<String, SchemaShape> schemas = new HashMap<>(baseline().schemas());
    schemas.put("LineageResponse", new SchemaShape(Map.of("balance_id", "string"), List.of()));
    ApiContract generated =
        new ApiContract(
            Map.of("POST /ledgers", CREATE_LEDGER, "GET /balances/{id}/lineage", landed), schemas);

    ContractDiff.Result result = ContractDiff.diff(base, generated);
    assertThat(result.problems()).isEmpty();
    assertThat(result.notes())
        .anySatisfy(n -> assertThat(n).contains("lineage").contains("landed"));

    Operation created =
        new Operation(
            List.of("201"), true, false, null, Map.of("201", "#LineageResponse"), false, null);
    ApiContract wrongStatus =
        new ApiContract(
            Map.of("POST /ledgers", CREATE_LEDGER, "GET /balances/{id}/lineage", created), schemas);
    assertThat(ContractDiff.diff(base, wrongStatus).problems())
        .singleElement()
        .asString()
        .contains("GET /balances/{id}/lineage");
  }

  @Test
  void aNewSchemaOnAnImplementedEndpointFails() {
    Operation create =
        new Operation(
            List.of("201"),
            true,
            false,
            "#CreateLedgerRequest",
            Map.of("201", "#LedgerV2"),
            false,
            null);
    Map<String, SchemaShape> schemas = new HashMap<>(baseline().schemas());
    schemas.put("LedgerV2", LEDGER);
    ApiContract generated = new ApiContract(Map.of("POST /ledgers", create), schemas);

    assertThat(ContractDiff.diff(baseline(), generated).problems())
        .anySatisfy(p -> assertThat(p).contains("LedgerV2"))
        .anySatisfy(p -> assertThat(p).contains("#Ledger").contains("#LedgerV2"));
  }

  private static ApiContract withLedger(SchemaShape ledger) {
    return new ApiContract(
        baseline().operations(), Map.of("Ledger", ledger, "CreateLedgerRequest", CREATE_REQUEST));
  }
}
