package com.jblink.ledger.integration.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import org.junit.jupiter.api.Test;

/** 05 §10, 07 §3: the caller's tenant always bounds the client's {@code filter_by}. */
class TenantFilterTest {

  @Test
  void noClientFilterIsJustTheTenant() {
    assertThat(TenantFilter.combine("tnt_b", null)).isEqualTo("tenant_id:=`tnt_b`");
    assertThat(TenantFilter.combine("tnt_b", "  ")).isEqualTo("tenant_id:=`tnt_b`");
  }

  @Test
  void aClientFilterIsAndedInsideParentheses() {
    assertThat(TenantFilter.combine("tnt_b", "currency:=USD || currency:=EUR"))
        .isEqualTo("tenant_id:=`tnt_b` && (currency:=USD || currency:=EUR)");
  }

  @Test
  void aClientTenantFilterCannotReplaceTheCallers() {
    assertThat(TenantFilter.combine("tnt_b", "tenant_id:=tnt_a"))
        .isEqualTo("tenant_id:=`tnt_b` && (tenant_id:=tnt_a)");
  }

  @Test
  void unbalancedParenthesesThatWouldEscapeTheGroupAreRefused() {
    for (String hostile :
        new String[] {
          "x:=1) || (tenant_id:=tnt_a", "x:=1)", "(x:=1", "a:=1) || tenant_id:=tnt_a"
        }) {
      assertThatThrownBy(() -> TenantFilter.combine("tnt_b", hostile))
          .isInstanceOf(ValidationException.class)
          .extracting(e -> ((ValidationException) e).code())
          .isEqualTo(ErrorCode.SRCH_QUERY_INVALID);
    }
  }

  @Test
  void parenthesesAndBackticksInsideQuotedValuesAreLiteral() {
    assertThat(TenantFilter.combine("tnt_b", "description:=`a ) b`"))
        .isEqualTo("tenant_id:=`tnt_b` && (description:=`a ) b`)");
    assertThatThrownBy(() -> TenantFilter.combine("tnt_b", "description:=`open"))
        .isInstanceOf(ValidationException.class);
  }
}
