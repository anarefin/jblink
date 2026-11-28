package com.jblink.ledger.common.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.FilterValidationException;
import com.jblink.ledger.common.exception.ValidationException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 05 §13.1 and §13.2 request parsing. Ports Jblink {@code internal/filter/filter_test.go} ({@code
 * TestResolveOperator}, {@code TestResolveLogicalOperator}, {@code TestParseFromQuery}, {@code
 * TestQueryOptionsDefaultSortOrder}) and {@code api/filter_helper_test.go}.
 */
class FilterRequestsTest {

  // TestResolveOperator
  @ParameterizedTest
  @CsvSource({
    "eq,EQ",
    "EQ,EQ",
    "ne,NE",
    "neq,NE",
    "gt,GT",
    "gte,GTE",
    "gteq,GTE",
    "lt,LT",
    "lte,LTE",
    "lteq,LTE",
    "in,IN",
    "between,BETWEEN",
    "like,LIKE",
    "ilike,ILIKE",
    "isnull,ISNULL",
    "isnotnull,ISNOTNULL"
  })
  void resolveOperator(String input, FilterOperator expected) {
    assertThat(FilterOperator.resolve(input)).contains(expected);
  }

  @Test
  void resolveOperatorRejectsUnknownNames() {
    assertThat(FilterOperator.resolve("badop")).isEmpty();
    assertThat(FilterOperator.resolve("")).isEmpty();
  }

  // TestResolveLogicalOperator
  @Test
  void resolveLogicalOperator() {
    assertThat(LogicalOperator.resolve("")).contains(LogicalOperator.AND);
    assertThat(LogicalOperator.resolve(" AND ")).contains(LogicalOperator.AND);
    assertThat(LogicalOperator.resolve("or")).contains(LogicalOperator.OR);
    assertThat(LogicalOperator.resolve("xor")).isEmpty();
  }

  // TestParseFromQuery: parses basic equality filter
  @Test
  void parsesBasicEqualityFilter() {
    FilterQuery q = query(Map.of("name_eq", "USD Ledger"));

    assertThat(q.filters())
        .containsExactly(FilterCondition.of("name", FilterOperator.EQ, "USD Ledger"));
    assertThat(q.logicalOperator()).isEqualTo(LogicalOperator.AND);
    assertThat(q.limit()).isEqualTo(10);
    assertThat(q.offset()).isZero();
    assertThat(q.sortOrder()).isEqualTo(SortOrder.DESC);
    assertThat(q.includeCount()).isFalse();
  }

  // TestParseFromQuery: parses IN operator with multiple values
  @Test
  void parsesInOperatorWithMultipleValues() {
    FilterCondition f = only(query(Map.of("currency_in", "USD, EUR,GBP")));

    assertThat(f.operator()).isEqualTo(FilterOperator.IN);
    assertThat(f.values()).containsExactly("USD", "EUR", "GBP");
  }

  // TestParseFromQuery: parses BETWEEN operator
  @Test
  void parsesBetweenOperator() {
    FilterCondition f = only(query(Map.of("amount_between", "100|500")));

    assertThat(f.operator()).isEqualTo(FilterOperator.BETWEEN);
    assertThat(f.values()).containsExactly(100L, 500L);
  }

  // TestParseFromQuery: returns error for invalid BETWEEN format
  @Test
  void returnsErrorForInvalidBetweenFormat() {
    assertThat(problems(Map.of("amount_between", "100")))
        .containsExactly(
            new FilterProblem(
                "amount_between",
                "between operator requires exactly 2 pipe-separated values (value1|value2)"));
  }

  // TestParseFromQuery: skips reserved parameters
  @Test
  void skipsReservedParameters() {
    Map<String, String> params = new LinkedHashMap<>();
    for (String reserved :
        List.of(
            "page",
            "per_page",
            "sort",
            "order",
            "order_by",
            "include",
            "with_queued",
            "from_source",
            "timestamp",
            "owner",
            "type")) {
      params.put(reserved, "x");
    }
    params.put("limit", "5");
    params.put("offset", "2");
    params.put("status_eq", "APPLIED");

    FilterQuery q = query(params);

    assertThat(q.filters())
        .containsExactly(FilterCondition.of("status", FilterOperator.EQ, "APPLIED"));
    assertThat(q.limit()).isEqualTo(5);
    assertThat(q.offset()).isEqualTo(2);
  }

  // TestParseFromQuery: enforces max filters limit
  @Test
  void enforcesMaxFiltersLimit() {
    Map<String, String> params = new LinkedHashMap<>();
    IntStream.range(0, 21).forEach(i -> params.put("meta_data.k" + i + "_eq", "v"));

    assertThat(problems(params))
        .singleElement()
        .satisfies(
            p -> assertThat(p.message()).isEqualTo("exceeded maximum number of filters (20)"));
  }

  // TestParseFromQuery: enforces max IN values limit
  @Test
  void enforcesMaxInValuesLimit() {
    String values = String.join(",", IntStream.range(0, 101).mapToObj(i -> "v" + i).toList());

    assertThat(problems(Map.of("currency_in", values)))
        .containsExactly(
            new FilterProblem("currency_in", "IN operator exceeds maximum values (100)"));
  }

  @Test
  void enforcesMaxValueLength() {
    assertThat(problems(Map.of("name_eq", "x".repeat(1001))))
        .containsExactly(new FilterProblem("name_eq", "value exceeds maximum length (1000 chars)"));
    assertThat(query(Map.of("name_eq", "x".repeat(1000))).filters()).hasSize(1);
  }

  // TestParseFromQuery: parses underscore fields correctly
  @Test
  void parsesUnderscoreFieldsCorrectly() {
    FilterCondition f = only(query(Map.of("created_at_gte", "2024-01-01")));

    assertThat(f.field()).isEqualTo("created_at");
    assertThat(f.operator()).isEqualTo(FilterOperator.GTE);
    assertThat(f.value()).isEqualTo("2024-01-01");
  }

  @Test
  void parsesMetaDataPaths() {
    FilterCondition f = only(query(Map.of("meta_data.customer_id_eq", "c1")));

    assertThat(f.field()).isEqualTo("meta_data.customer_id");
    assertThat(f.value()).isEqualTo("c1");
  }

  // TestParseFromQuery: handles isnull operator
  @Test
  void handlesIsNullOperator() {
    FilterCondition f = only(query(Map.of("identity_id_isnull", "true")));

    assertThat(f.operator()).isEqualTo(FilterOperator.ISNULL);
    assertThat(f.value()).isNull();
    assertThat(f.values()).isEmpty();
  }

  @Test
  void scalarValuesAreTypedLikeJblinkParseValue() {
    assertThat(only(query(Map.of("a_eq", "42"))).value()).isEqualTo(42L);
    assertThat(only(query(Map.of("a_eq", "4.50"))).value()).isEqualTo(new BigDecimal("4.50"));
    assertThat(only(query(Map.of("a_eq", "true"))).value()).isEqualTo(true);
    assertThat(only(query(Map.of("a_eq", "false"))).value()).isEqualTo(false);
    assertThat(only(query(Map.of("a_eq", "USD"))).value()).isEqualTo("USD");
  }

  // TestParseFromQuery: parses logical_operator from query
  @Test
  void parsesLogicalOperatorFromQuery() {
    assertThat(query(Map.of("name_eq", "a", "logical_operator", "or")).logicalOperator())
        .isEqualTo(LogicalOperator.OR);
  }

  // TestParseFromQuery: defaults logical_operator to and when omitted
  @Test
  void defaultsLogicalOperatorToAndWhenOmitted() {
    assertThat(query(Map.of("name_eq", "a")).logicalOperator()).isEqualTo(LogicalOperator.AND);
  }

  // TestParseFromQuery: returns error for invalid logical_operator;
  // TestHasFiltersTreatsParseErrorsAsFilters
  @Test
  void returnsErrorForInvalidLogicalOperator() {
    assertThat(problems(Map.of("logical_operator", "xor")))
        .containsExactly(
            new FilterProblem(
                "logical_operator", "invalid logical_operator: must be 'and' or 'or'"));
  }

  @Test
  void anUnknownOperatorSuffixIsRejected() {
    assertThat(problems(Map.of("name_badop", "x")))
        .containsExactly(new FilterProblem("name_badop", "invalid operator 'badop'"));
    assertThat(problems(Map.of("name", "x")))
        .containsExactly(
            new FilterProblem("name", "invalid filter parameter: expected <field>_<operator>"));
  }

  @Test
  void everyProblemIsReportedInOneValidationError() {
    Map<String, String> params = new LinkedHashMap<>();
    params.put("logical_operator", "xor");
    params.put("name_badop", "x");

    assertThatThrownBy(() -> query(params))
        .isInstanceOfSatisfying(
            FilterValidationException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.GEN_VALIDATION_ERROR);
              assertThat(e.getMessage()).isEqualTo("invalid filter parameters");
              assertThat(e.problems()).hasSize(2);
              assertThat(e.details()).isEqualTo(e.problems());
            });
  }

  @ParameterizedTest
  @CsvSource({
    "limit,abc,Invalid limit value",
    "limit,0,Invalid limit value",
    "limit,101,Invalid limit value",
    "offset,-1,Invalid offset value"
  })
  void invalidPaginationIsAValidationError(String name, String value, String message) {
    assertThatThrownBy(() -> query(Map.of(name, value)))
        .isInstanceOf(ValidationException.class)
        .isNotInstanceOf(FilterValidationException.class)
        .hasMessage(message);
  }

  // filter_helper_test.go: TestParseFiltersFromBodyLogicalOperator
  @Test
  void bodyAcceptsOrAndDefaultsToAnd() {
    assertThat(body("or", null, null, null, null).logicalOperator()).isEqualTo(LogicalOperator.OR);
    assertThat(body(null, null, null, null, null).logicalOperator()).isEqualTo(LogicalOperator.AND);
  }

  @Test
  void bodyRejectsInvalidLogicalOperator() {
    assertThatThrownBy(() -> body("xor", null, null, null, null))
        .isInstanceOf(FilterValidationException.class)
        .hasMessage("invalid logical_operator: must be 'and' or 'or'");
  }

  // ledger_api_test.go TestFilterLedgers: oversized / negative / zero limit
  @Test
  void bodyLimitIsOneToOneHundredAndZeroMeansTheDefault() {
    assertThat(body(null, null, null, null, null).limit()).isEqualTo(20);
    assertThat(body(null, 0, null, null, null).limit()).isEqualTo(20);
    assertThat(body(null, 100, null, null, null).limit()).isEqualTo(100);
    assertThatThrownBy(() -> body(null, 500, null, null, null))
        .isInstanceOf(ValidationException.class)
        .hasMessage("limit must be between 1 and 100");
    assertThatThrownBy(() -> body(null, -1, null, null, null))
        .isInstanceOf(ValidationException.class)
        .hasMessage("limit must be between 1 and 100");
  }

  // TestQueryOptionsDefaultSortOrder
  @Test
  void bodySortOrderDefaultsToDescAndSortByIsNormalised() {
    assertThat(body(null, null, -5, null, null).offset()).isZero();
    assertThat(body(null, null, null, null, null).sortOrder()).isEqualTo(SortOrder.DESC);
    assertThat(body(null, null, null, null, "bogus").sortOrder()).isEqualTo(SortOrder.DESC);
    assertThat(body(null, null, null, " Name ", "ASC").sortOrder()).isEqualTo(SortOrder.ASC);
    assertThat(body(null, null, null, " Name ", "ASC").sortBy()).isEqualTo("name");
    assertThat(body(null, null, null, " ", null).sortBy()).isNull();
  }

  @Test
  void bodyResolvesOperatorsAndReportsUnknownOnes() {
    FilterQuery q =
        FilterRequests.fromBody(
            List.of(
                new FilterRequests.RawFilter("name", "eq", "a", null),
                new FilterRequests.RawFilter("currency", "IN", null, List.of("USD", "EUR"))),
            null,
            null,
            null,
            null,
            null,
            true);
    assertThat(q.filters())
        .containsExactly(
            FilterCondition.of("name", FilterOperator.EQ, "a"),
            new FilterCondition("currency", FilterOperator.IN, null, List.of("USD", "EUR")));
    assertThat(q.includeCount()).isTrue();

    assertThatThrownBy(() ->
            FilterRequests.fromBody(
                List.of(new FilterRequests.RawFilter("name", "badop", "x", null)),
                null,
                null,
                null,
                null,
                null,
                false))
        .isInstanceOfSatisfying(
            FilterValidationException.class,
            e ->
                assertThat(e.problems())
                    .containsExactly(
                        new FilterProblem(
                            "name",
                            "invalid operator 'badop' for field 'name': must be one of eq, ne,"
                                + " gt, gte, lt, lte, in, between, like, ilike, isnull,"
                                + " isnotnull")));
  }

  private static FilterQuery query(Map<String, String> params) {
    Map<String, List<String>> multi = new LinkedHashMap<>();
    params.forEach((k, v) -> multi.put(k, List.of(v)));
    return FilterRequests.fromQuery(multi, 10);
  }

  private static List<FilterProblem> problems(Map<String, String> params) {
    List<FilterProblem> found = new ArrayList<>();
    try {
      query(params);
    } catch (FilterValidationException e) {
      found.addAll(e.problems());
    }
    return found;
  }

  private static FilterCondition only(FilterQuery q) {
    assertThat(q.filters()).hasSize(1);
    return q.filters().getFirst();
  }

  private static FilterQuery body(
      @Nullable String logical,
      @Nullable Integer limit,
      @Nullable Integer offset,
      @Nullable String sortBy,
      @Nullable String sortOrder) {
    return FilterRequests.fromBody(List.of(), logical, limit, offset, sortBy, sortOrder, false);
  }
}
