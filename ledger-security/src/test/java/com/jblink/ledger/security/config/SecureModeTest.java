package com.jblink.ledger.security.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;

/** 07 §4.1, 10 §4: {@code ledger.security.secure=false} only under profile {@code local}. */
@ExtendWith(OutputCaptureExtension.class)
class SecureModeTest {

  static final java.util.List<LedgerSecurityProperties.CallerEntry> CALLERS =
      java.util.List.of(
          new LedgerSecurityProperties.CallerEntry(
              "spiffe://jblink.local/gateway", java.util.List.of("poster")));

  static final LedgerSecurityProperties INSECURE =
      new LedgerSecurityProperties(false, null, CALLERS);

  @Test
  void secureByDefault() {
    assertThat(
            SecurityConfiguration.enforceAuthentication(
                new LedgerSecurityProperties(true, null, CALLERS), env("local")))
        .isTrue();
  }

  @Test
  void insecureUnderLocalDisablesAuthWithAWarning(CapturedOutput output) {
    assertThat(SecurityConfiguration.enforceAuthentication(INSECURE, env("local"))).isFalse();
    assertThat(output.getAll()).contains("SECURITY WARNING").contains("DISABLED");
  }

  @Test
  void insecureUnderProdFailsStartUp() {
    assertThatThrownBy(() -> SecurityConfiguration.enforceAuthentication(INSECURE, env("prod")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("prod");
    assertThatThrownBy(
            () -> SecurityConfiguration.enforceAuthentication(INSECURE, env("local", "prod")))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void insecureWithoutLocalIsIgnored(CapturedOutput output) {
    assertThat(SecurityConfiguration.enforceAuthentication(INSECURE, env("api", "worker")))
        .isTrue();
    assertThat(output.getAll()).contains("is ignored");
  }

  private static MockEnvironment env(String... profiles) {
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles(profiles);
    return env;
  }
}
