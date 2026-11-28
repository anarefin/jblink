package com.jblink.ledger.common.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.UnauthorizedException;
import org.junit.jupiter.api.Test;

/** 07 §2: services read the bound tenant, and refuse to act for none. */
class TenantContextTest {

  @Test
  void requireReturnsTheBoundTenantAndRefusesWhenNoneIsBound() {
    assertThat(TenantContext.callAs("tnt_1", TenantContext::require)).isEqualTo("tnt_1");
    assertThatThrownBy(TenantContext::require)
        .isInstanceOfSatisfying(
            UnauthorizedException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.AUTH_MISSING_PRINCIPAL))
        .hasMessage("no tenant bound");
  }
}
