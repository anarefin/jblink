package com.jblink.ledger.persistence.specification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.FilterValidationException;
import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterProblem;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * 05 §13.2 compilation to parameterised native SQL. Ports Jblink {@code
 * internal/filter/filter_test.go} ({@code TestValidate}, {@code TestBuild}, {@code
 * TestBuildWithOptions}, {@code TestBuildConditionExpression}, {@code TestBuildOrderBy}, {@code
 * TestValidateSortByForTable}, {@code TestBuildBalanceIdCondition}) plus the SQL-injection cases of
 * 10 §4: a hostile field or {@code meta_data} key is refused, and a hostile value only ever travels
 * as a bound parameter.
 */
class FilterCompilerTest {

  /**
   * A transactions whitelist registered the way ticket 11 will, including the virtual {@code
   * balance_id}: no new parsing or compiling code is needed for another entity.
   */
  static final FilterSchema TRANSACTIONS =
      FilterSchema.builder("transactions")
          .column("transaction_id", ColumnType.TEXT)
          .column("amount", ColumnType.NUMERIC)
          .column("currency", ColumnType.TEXT)
          .column("source", ColumnType.TEXT)
          .column("destination", ColumnType.TEXT)
          .column("status", ColumnType.TEXT)
          .column("created_at", ColumnType.TIMESTAMP)
          .anyOf("balance_id", ColumnType.TEXT, "source", "destination")
          .metaData("meta_data")
          .defaultSort("created_at")
          .tieBreaker("id")
          .build();

  // TestValidate: validates known fields for transactions; TestBuild: builds equality condition
  @Test
  void buildsEqualityCondition() {
    CompiledFilter c = compile(FilterSchemas.LEDGERS, eq("name", "USD"));

    assertThat(c.where()).isEqualTo("(name = :p1)");
    assertThat(c.parameters()).containsEntry("p1", "USD").hasSize(1);
    assertThat(c.orderBy()).isEqualTo("created_at DESC, id DESC");
  }

  @Test
  void noFiltersCompileToNoCondition() {
    CompiledFilter c = compile(FilterSchemas.LEDGERS);

    assertThat(c.where()).isEmpty();
    assertThat(c.parameters()).isEmpty();
  }

  // TestBuild: builds multiple conditions; TestBuildConditionExpression: joins with and by default
  @Test
  void joinsWithAndByDefault() {
    CompiledFilter c = compile(FilterSchemas.LEDGERS, eq("name", "a"), eq("ledger_id", "b"));

    assertThat(c.where()).isEqualTo("(name = :p1) AND (ledger_id = :p2)");
  }

  // TestBuildConditionExpression: joins with or and wraps conditions
  @Test
  void joinsWithOrAndWrapsConditions() {
    CompiledFilter c =
        FilterCompiler.compile(
            FilterSchemas.LEDGERS,
            new FilterQuery(
                List.of(eq("name", "a"), eq("name", "b")),
                LogicalOperator.OR,
                20,
                0,
                null,
                SortOrder.DESC,
                false));

    assertThat(c.where()).isEqualTo("(name = :p1) OR (name = :p2)");
  }

  // TestBuild: builds string IN with ANY using one placeholder
  @Test
  void buildsInWithOneCollectionParameter() {
    CompiledFilter c =
        compile(TRANSACTIONS, values("currency", FilterOperator.IN, List.of("USD", "EUR")));

    assertThat(c.where()).isEqualTo("(currency IN (:p1))");
    assertThat(c.parameters()).containsEntry("p1", List.of("USD", "EUR"));
  }

  // TestBuild: builds BETWEEN condition
  @Test
  void buildsBetweenConditionWithNumericOperands() {
    CompiledFilter c =
        compile(TRANSACTIONS, values("amount", FilterOperator.BETWEEN, List.of(1L, "2.5")));

    assertThat(c.where()).isEqualTo("(amount BETWEEN :p1 AND :p2)");
    assertThat(c.parameters())
        .containsEntry("p1", new BigDecimal("1"))
        .containsEntry("p2", new BigDecimal("2.5"));
  }

  // TestBuild: builds IS NULL condition
  @Test
  void buildsNullChecksWithoutParameters() {
    assertThat(
            compile(TRANSACTIONS, FilterCondition.of("status", FilterOperator.ISNULL, null))
                .where())
        .isEqualTo("(status IS NULL)");
    assertThat(
            compile(TRANSACTIONS, FilterCondition.of("status", FilterOperator.ISNOTNULL, null))
                .where())
        .isEqualTo("(status IS NOT NULL)");
  }

  @Test
  void comparisonAndPatternOperatorsBindTheirOperand() {
    assertThat(compile(TRANSACTIONS, op("amount", FilterOperator.GT, 5L)).where())
        .isEqualTo("(amount > :p1)");
    assertThat(compile(TRANSACTIONS, op("amount", FilterOperator.GTE, 5L)).where())
        .isEqualTo("(amount >= :p1)");
    assertThat(compile(TRANSACTIONS, op("amount", FilterOperator.LT, 5L)).where())
        .isEqualTo("(amount < :p1)");
    assertThat(compile(TRANSACTIONS, op("amount", FilterOperator.LTE, 5L)).where())
        .isEqualTo("(amount <= :p1)");
    assertThat(compile(TRANSACTIONS, op("status", FilterOperator.NE, "VOID")).where())
        .isEqualTo("(status <> :p1)");
    assertThat(compile(FilterSchemas.LEDGERS, op("name", FilterOperator.LIKE, "%USD%")).where())
        .isEqualTo("(name LIKE :p1)");
    assertThat(compile(FilterSchemas.LEDGERS, op("name", FilterOperator.ILIKE, "%usd%")).where())
        .isEqualTo("(name ILIKE :p1)");
  }

  @Test
  void timestampEqualityMatchesTheWholeUnitOfTheGivenPrecision() {
    CompiledFilter day = compile(FilterSchemas.LEDGERS, eq("created_at", "2024-01-15"));
    assertThat(day.where()).isEqualTo("(created_at >= :p1 AND created_at < :p2)");
    assertThat(day.parameters())
        .containsEntry("p1", Instant.parse("2024-01-15T00:00:00Z"))
        .containsEntry("p2", Instant.parse("2024-01-16T00:00:00Z"));

    CompiledFilter second =
        compile(FilterSchemas.LEDGERS, eq("created_at", "2024-01-15T10:20:30Z"));
    assertThat(second.parameters())
        .containsEntry("p1", Instant.parse("2024-01-15T10:20:30Z"))
        .containsEntry("p2", Instant.parse("2024-01-15T10:20:31Z"));

    CompiledFilter gte =
        compile(FilterSchemas.LEDGERS, op("created_at", FilterOperator.GTE, "2024-01-15 10:20"));
    assertThat(gte.where()).isEqualTo("(created_at >= :p1)");
    assertThat(gte.parameters()).containsEntry("p1", Instant.parse("2024-01-15T10:20:00Z"));
  }

  @Test
  void metaDataEqualityIsAJsonbContainmentOfABoundDocument() {
    CompiledFilter c = compile(FilterSchemas.LEDGERS, eq("meta_data.customer_id", "c1"));

    assertThat(c.where()).isEqualTo("(meta_data @> CAST(:p1 AS jsonb))");
    assertThat(c.parameters()).containsEntry("p1", "{\"customer_id\":\"c1\"}");

    assertThat(compile(FilterSchemas.LEDGERS, eq("meta_data.tier", 3L)).parameters())
        .containsEntry("p1", "{\"tier\":3}");
    assertThat(compile(FilterSchemas.LEDGERS, eq("meta_data.vip", true)).parameters())
        .containsEntry("p1", "{\"vip\":true}");
  }

  @Test
  void metaDataComparisonsUseANumericCastWhenTheOperandIsNumeric() {
    CompiledFilter c =
        compile(FilterSchemas.LEDGERS, op("meta_data.score", FilterOperator.GT, 10L));

    assertThat(c.where())
        .isEqualTo(
            "((CASE WHEN jsonb_extract_path_text(meta_data, :p1) ~ '^(-|)[0-9]+([.][0-9]+|)$'"
                + " THEN CAST(jsonb_extract_path_text(meta_data, :p1) AS numeric) END) > :p2)");
    assertThat(c.parameters())
        .containsEntry("p1", "score")
        .containsEntry("p2", new BigDecimal("10"));

    CompiledFilter text =
        compile(FilterSchemas.LEDGERS, op("meta_data.code", FilterOperator.ILIKE, "ab%"));
    assertThat(text.where()).isEqualTo("(jsonb_extract_path_text(meta_data, :p1) ILIKE :p2)");

    CompiledFilter in =
        compile(
            FilterSchemas.LEDGERS, values("meta_data.code", FilterOperator.IN, List.of("a", 1L)));
    assertThat(in.where()).isEqualTo("(jsonb_extract_path_text(meta_data, :p1) IN (:p2))");
    assertThat(in.parameters()).containsEntry("p2", List.of("a", "1"));

    assertThat(
            compile(
                    FilterSchemas.LEDGERS,
                    FilterCondition.of("meta_data.x", FilterOperator.ISNULL, null))
                .where())
        .isEqualTo("(jsonb_extract_path_text(meta_data, :p1) IS NULL)");
  }

  // TestBuildBalanceIdCondition: eq / neq / in / isnull / isnotnull
  @Test
  void aVirtualFieldMatchesAnyOfItsColumns() {
    assertThat(compile(TRANSACTIONS, eq("balance_id", "bln_1")).where())
        .isEqualTo("((source = :p1 OR destination = :p1))");
    assertThat(compile(TRANSACTIONS, op("balance_id", FilterOperator.NE, "bln_1")).where())
        .isEqualTo("((source <> :p1 AND destination <> :p1))");
    assertThat(
            compile(TRANSACTIONS, values("balance_id", FilterOperator.IN, List.of("a", "b")))
                .where())
        .isEqualTo("((source IN (:p1) OR destination IN (:p1)))");
    assertThat(
            compile(TRANSACTIONS, FilterCondition.of("balance_id", FilterOperator.ISNULL, null))
                .where())
        .isEqualTo("((source IS NULL AND destination IS NULL))");
    assertThat(
            compile(TRANSACTIONS, FilterCondition.of("balance_id", FilterOperator.ISNOTNULL, null))
                .where())
        .isEqualTo("((source IS NOT NULL OR destination IS NOT NULL))");
  }

  @Test
  void aVirtualFieldRefusesOperatorsItDoesNotImplement() {
    assertThat(problems(TRANSACTIONS, op("balance_id", FilterOperator.GT, "x")))
        .containsExactly(
            new FilterProblem(
                "balance_id",
                "operator 'gt' is not supported for field 'balance_id' on transactions: must be"
                    + " one of eq, ne, in, isnull, isnotnull"));
  }

  // TestBuildBalanceIdCondition: balance_id ignored for non-transactions table
  // TestValidate: rejects unknown fields; TestBuild: returns error for invalid field
  @Test
  void rejectsUnknownFields() {
    assertThat(problems(FilterSchemas.LEDGERS, eq("balance_id", "x")))
        .containsExactly(
            new FilterProblem("balance_id", "invalid field 'balance_id' for table 'ledgers'"));
  }

  // TestValidate: allows meta_data prefix with valid key / rejects meta_data with invalid key
  // format
  @Test
  void rejectsMetaDataWithInvalidKeyFormat() {
    for (String key :
        List.of("1abc", "a-b", "a'b", "a b", "", "a.b", "x');DROP TABLE ledgers;--")) {
      assertThat(problems(FilterSchemas.LEDGERS, eq("meta_data." + key, "v")))
          .singleElement()
          .satisfies(p ->
              assertThat(p.message())
                  .isEqualTo(
                      "invalid JSON key '"
                          + key
                          + "' in field 'meta_data."
                          + key
                          + "': must match pattern ^[a-zA-Z][a-zA-Z0-9_]*$"));
    }
  }

  @Test
  void aHostileFieldNameIsRefusedAndNeverReachesTheSql() {
    String hostile = "name = name OR 1=1; DROP TABLE ledger.ledgers; --";

    assertThat(problems(FilterSchemas.LEDGERS, eq(hostile, "x")))
        .containsExactly(
            new FilterProblem(hostile, "invalid field '" + hostile + "' for table 'ledgers'"));
  }

  @Test
  void aHostileValueOnlyEverTravelsAsABoundParameter() {
    String hostile = "x' OR '1'='1'; DROP TABLE ledger.ledgers; --";

    CompiledFilter c =
        compile(FilterSchemas.LEDGERS, eq("name", hostile), eq("meta_data.k", hostile));

    assertThat(c.where()).doesNotContain(hostile).doesNotContain("DROP");
    assertThat(c.parameters()).containsEntry("p1", hostile);
    assertThat(c.parameters().get("p2")).asString().contains("DROP");
  }

  // TestValidate: arity; TestBuild: returns error for unknown operator instead of dropping filter
  @Test
  void malformedOperandsAreRefusedRatherThanDropped() {
    assertThat(problems(TRANSACTIONS, values("currency", FilterOperator.IN, List.of())))
        .extracting(FilterProblem::message)
        .containsExactly(
            "operator 'in' for field 'currency' requires at least one value in 'values'");
    assertThat(problems(TRANSACTIONS, values("amount", FilterOperator.BETWEEN, List.of(1L))))
        .extracting(FilterProblem::message)
        .containsExactly(
            "operator 'between' for field 'amount' requires exactly two values in 'values', got 1");
    assertThat(problems(TRANSACTIONS, op("currency", FilterOperator.EQ, null)))
        .extracting(FilterProblem::message)
        .containsExactly("operator 'eq' for field 'currency' requires a value");
    assertThat(problems(TRANSACTIONS, op("amount", FilterOperator.GT, "lots")))
        .extracting(FilterProblem::message)
        .containsExactly("invalid value for field 'amount': expected a number");
    assertThat(problems(TRANSACTIONS, op("created_at", FilterOperator.GT, "yesterday")))
        .extracting(FilterProblem::message)
        .containsExactly("invalid value for field 'created_at': expected a date or timestamp");
    assertThat(problems(TRANSACTIONS, op("amount", FilterOperator.LIKE, "1%")))
        .extracting(FilterProblem::message)
        .containsExactly("operator 'like' is only supported on text fields, not 'amount'");
    assertThat(problems(FilterSchemas.LEDGERS, op("meta_data", FilterOperator.EQ, "x")))
        .extracting(FilterProblem::message)
        .containsExactly(
            "field 'meta_data' supports only isnull and isnotnull; filter on meta_data.<key>");
  }

  @Test
  void everyProblemIsReportedTogether() {
    assertThatThrownBy(
            () -> compile(FilterSchemas.LEDGERS, eq("nope", "x"), eq("meta_data.1", "x")))
        .isInstanceOfSatisfying(
            FilterValidationException.class, e -> assertThat(e.problems()).hasSize(2));
  }

  // TestBuildWithOptions: builds with sort options; TestBuildOrderBy
  @Test
  void sortsByAnyWhitelistedColumn() {
    assertThat(sorted(FilterSchemas.LEDGERS, "name", SortOrder.ASC).orderBy())
        .isEqualTo("name ASC, id ASC");
    assertThat(sorted(TRANSACTIONS, "amount", SortOrder.DESC).orderBy())
        .isEqualTo("amount DESC, id DESC");
  }

  // TestValidateSortByForTable: rejects invalid field / SQL injection attempt / malformed sort_by
  @Test
  void rejectsSortFieldsOutsideTheWhitelist() {
    for (String sortBy :
        List.of("bogus", "name; DROP TABLE ledgers", "meta_data.k", "balance_id")) {
      FilterSchema schema = sortBy.equals("balance_id") ? TRANSACTIONS : FilterSchemas.LEDGERS;
      assertThatThrownBy(() -> sorted(schema, sortBy, SortOrder.ASC))
          .isInstanceOfSatisfying(
              FilterValidationException.class,
              e ->
                  assertThat(e.problems())
                      .containsExactly(new FilterProblem("sort_by", "invalid sort_by field")));
    }
  }

  @Test
  void aSchemaRefusesColumnNamesThatAreNotPlainIdentifiers() {
    assertThatThrownBy(() -> FilterSchema.builder("x").column("a", "a;drop", ColumnType.TEXT))
        .isInstanceOf(IllegalArgumentException.class);
  }

  // TestGetValidFieldsForTable: ledgers
  @Test
  void theLedgerWhitelistIsExactlyThatOf05Section13() {
    assertThat(FilterSchemas.LEDGERS.fieldNames())
        .containsExactlyInAnyOrder("ledger_id", "name", "created_at", "meta_data");
  }

  // TestGetValidFieldsForTable (balances)
  @Test
  void theBalanceWhitelistIsExactlyThatOf05Section13WithNumericAmounts() {
    List<String> amounts =
        List.of(
            "balance",
            "credit_balance",
            "debit_balance",
            "inflight_balance",
            "inflight_credit_balance",
            "inflight_debit_balance");
    assertThat(FilterSchemas.BALANCES.fieldNames())
        .containsExactlyInAnyOrder(
            "balance_id",
            "ledger_id",
            "identity_id",
            "indicator",
            "currency",
            "balance",
            "credit_balance",
            "debit_balance",
            "inflight_balance",
            "inflight_credit_balance",
            "inflight_debit_balance",
            "created_at",
            "meta_data");
    for (String amount : amounts) {
      assertThat(FilterSchemas.BALANCES.field(amount).orElseThrow().type())
          .isEqualTo(ColumnType.NUMERIC);
    }
  }

  private static CompiledFilter compile(FilterSchema schema, FilterCondition... filters) {
    return FilterCompiler.compile(
        schema,
        new FilterQuery(List.of(filters), LogicalOperator.AND, 20, 0, null, SortOrder.DESC, false));
  }

  private static CompiledFilter sorted(FilterSchema schema, String sortBy, SortOrder order) {
    return FilterCompiler.compile(
        schema, new FilterQuery(List.of(), LogicalOperator.AND, 20, 0, sortBy, order, false));
  }

  private static List<FilterProblem> problems(FilterSchema schema, FilterCondition... filters) {
    try {
      compile(schema, filters);
    } catch (FilterValidationException e) {
      return e.problems();
    }
    return List.of();
  }

  private static FilterCondition eq(String field, Object value) {
    return FilterCondition.of(field, FilterOperator.EQ, value);
  }

  private static FilterCondition op(String field, FilterOperator operator, @Nullable Object value) {
    return FilterCondition.of(field, operator, value);
  }

  private static FilterCondition values(
      String field, FilterOperator operator, List<@Nullable Object> values) {
    return new FilterCondition(field, operator, null, values);
  }
}
