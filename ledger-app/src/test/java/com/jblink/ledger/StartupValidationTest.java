package com.jblink.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;

/** 09 §1: the datasource URL and the Redis address are required at start-up. */
class StartupValidationTest {

  @Test
  void failsWithAValidationErrorWhenTheDatasourceUrlIsMissing() {
    Throwable failure = start("--spring.data.redis.url=redis://localhost:1");

    assertThat(failure).hasRootCauseInstanceOf(BindValidationException.class);
    assertThat(rootMessage(failure)).contains("spring.datasource.url");
  }

  @Test
  void failsWithAValidationErrorWhenTheRedisAddressIsMissing() {
    Throwable failure = start("--spring.datasource.url=jdbc:postgresql://localhost:1/ledger");

    assertThat(failure).hasRootCauseInstanceOf(BindValidationException.class);
    assertThat(rootMessage(failure)).contains("spring.data.redis").contains("Redis address");
  }

  @Test
  void rejectsAnUnknownCommand() {
    Throwable failure =
        start(
            "--spring.datasource.url=jdbc:postgresql://localhost:1/ledger",
            "--spring.data.redis.url=redis://localhost:1",
            "--ledger.command=drop-everything");

    assertThat(failure).hasRootCauseInstanceOf(BindValidationException.class);
    assertThat(rootMessage(failure)).contains("ledger.command");
  }

  @Test
  void rejectsTheRemovedReindexCommandWithAClearMessage() {
    Throwable failure =
        start(
            "--spring.datasource.url=jdbc:postgresql://localhost:1/ledger",
            "--spring.data.redis.url=redis://localhost:1",
            "--ledger.command=reindex");

    assertThat(failure).hasRootCauseInstanceOf(BindValidationException.class);
    assertThat(rootMessage(failure)).contains("ledger.command").contains("reindex was removed");
  }

  // ADR 0005: no default callers. A deployment that configures none fails closed, naming the
  // setting (only the main application.yml here: the test config lists callers).
  @Test
  void failsClosedWithAClearMessageWhenNoCallerIsConfigured() {
    Throwable failure =
        start(
            "--spring.config.location=classpath:/application.yml",
            "--spring.datasource.url=jdbc:postgresql://localhost:1/ledger",
            "--spring.data.redis.url=redis://localhost:1");

    assertThat(rootMessage(failure))
        .contains("ledger.security.callers is empty")
        .contains("spiffe-id");
  }

  private static Throwable start(String... args) {
    SpringApplication app = new SpringApplication(LedgerApplication.class);
    app.setDefaultProperties(java.util.Map.of("server.port", "0"));
    Throwable failure = catchThrowable(() -> app.run(args).close());
    assertThat(failure).as("start-up should fail").isNotNull();
    return failure;
  }

  private static String rootMessage(Throwable failure) {
    Throwable root = failure;
    while (root.getCause() != null) {
      root = root.getCause();
    }
    return String.valueOf(root.getMessage());
  }
}
