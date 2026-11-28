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
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The transactions whitelist of 05 §13.2 (Jblink {@code validation.go:70}, {@code sql_special.go}):
 * the virtual {@code balance_id} and {@code indicator} fields.
 */
class TransactionFilterSchemaTest {

  @Test
  void theWhitelistIsJblinks() {
    assertThat(FilterSchemas.TRANSACTIONS.fieldNames())
        .containsExactlyInAnyOrder(
            "transaction_id",
            "parent_transaction",
            "amount",
            "currency",
            "source",
            "destination",
            "balance_id",
            "reference",
            "status",
            "created_at",
            "effective_date",
            "indicator",
            "description",
            "precision",
            "meta_data");
  }

  @Test
  void balanceIdMatchesEitherSide() {
    assertThat(compile(FilterCondition.of("balance_id", FilterOperator.EQ, "bln_1")).where())
        .isEqualTo("((source = :p1 OR destination = :p1))");
    assertThat(problems(FilterCondition.of("balance_id", FilterOperator.LIKE, "bln%")))
        .extracting(FilterProblem::message)
        .containsExactly(
            "operator 'like' is not supported for field 'balance_id' on transactions: must be one"
                + " of eq, ne, in, isnull, isnotnull");
  }

  // Jblink buildIndicatorCondition: rows whose source or destination balance has the indicator.
  @Test
  void indicatorMatchesRowsWhoseSourceOrDestinationBalanceHasIt() {
    CompiledFilter c = compile(FilterCondition.of("indicator", FilterOperator.EQ, "@World"));
    assertThat(c.where())
        .isEqualTo(
            "((source IN (SELECT b.balance_id FROM ledger.balances b WHERE b.indicator = :p1)"
                + " OR destination IN (SELECT b.balance_id FROM ledger.balances b"
                + " WHERE b.indicator = :p1)))");
    assertThat(c.parameters()).containsEntry("p1", "@World").hasSize(1);

    assertThat(
            compile(new FilterCondition("indicator", FilterOperator.IN, null, List.of("@A", "@B")))
                .where())
        .contains("WHERE b.indicator IN (:p1)");
    assertThat(compile(FilterCondition.of("indicator", FilterOperator.ILIKE, "@w%")).where())
        .contains("WHERE b.indicator ILIKE :p1");
    assertThat(compile(FilterCondition.of("indicator", FilterOperator.ISNULL, null)).where())
        .contains("WHERE b.indicator IS NULL");
  }

  @Test
  void virtualFieldsCannotBeSortedOn() {
    for (String field : List.of("balance_id", "indicator", "meta_data")) {
      assertThatThrownBy(() -> FilterCompiler.compile(FilterSchemas.TRANSACTIONS, sorted(field)))
          .isInstanceOf(FilterValidationException.class);
    }
    assertThat(FilterCompiler.compile(FilterSchemas.TRANSACTIONS, sorted("amount")).orderBy())
        .isEqualTo("amount ASC, id ASC");
  }

  @Test
  void columnsOutsideTheWhitelistAreRefused() {
    for (String field : List.of("hash", "tenant_id", "request_fingerprint", "chain_hash", "id")) {
      assertThat(problems(FilterCondition.of(field, FilterOperator.EQ, "x")))
          .extracting(FilterProblem::message)
          .containsExactly("invalid field '" + field + "' for table 'transactions'");
    }
  }

  // fix/08 bounds: an operand outside Money.isBounded is refused before any toPlainString.
  @Test
  void numbersOutsideTheBoundedWindowAreRefused() {
    String huge = "9".repeat(100);
    for (Object value :
        List.<Object>of(
            new java.math.BigDecimal("1E+999999999"),
            new java.math.BigDecimal("1E-999999999"),
            huge,
            new java.math.BigInteger(huge))) {
      for (String field : List.of("amount", "reference", "meta_data.n")) {
        assertThat(problems(FilterCondition.of(field, FilterOperator.GT, value)))
            .extracting(FilterProblem::message)
            .containsExactly("invalid value for field '" + field + "': number out of range");
      }
      assertThat(
              problems(new FilterCondition("amount", FilterOperator.IN, null, List.of(1, value))))
          .hasSize(1);
    }
    assertThat(
            compile(
                    FilterCondition.of(
                        "amount", FilterOperator.GT, new java.math.BigDecimal("1.5")))
                .parameters())
        .containsEntry("p1", new java.math.BigDecimal("1.5"));
  }

  private static FilterQuery sorted(String field) {
    return new FilterQuery(List.of(), LogicalOperator.AND, 20, 0, field, SortOrder.ASC, false);
  }

  private static CompiledFilter compile(FilterCondition f) {
    return FilterCompiler.compile(FilterSchemas.TRANSACTIONS, query(f));
  }

  private static List<FilterProblem> problems(FilterCondition f) {
    try {
      FilterCompiler.compile(FilterSchemas.TRANSACTIONS, query(f));
    } catch (FilterValidationException e) {
      return e.problems();
    }
    throw new AssertionError("expected a refusal");
  }

  private static FilterQuery query(@Nullable FilterCondition f) {
    return new FilterQuery(
        f == null ? List.of() : List.of(f),
        LogicalOperator.AND,
        20,
        0,
        null,
        SortOrder.DESC,
        false);
  }
}
