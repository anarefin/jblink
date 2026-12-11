package com.jblink.ledger.app.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.web.mapper.BalanceMapper;
import com.jblink.ledger.web.mapper.TransactionMapper;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Q17: an unset date is left out of a response; a set date is written unchanged. */
class ResponseDatesJsonTest {

  private static final Instant CREATED = Instant.parse("2026-01-02T09:04:05Z");

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
          .withUserConfiguration(JsonConfiguration.class);

  @Test
  void aBalanceWithoutAnInflightExpiryOmitsTheField() {
    withJson(
        BalanceMapper.toResponse(balance(null)),
        json -> {
          assertThat(json.has("inflight_expires_at")).isFalse();
          assertThat(json.get("created_at").asString()).isEqualTo("2026-01-02T09:04:05Z");
        });
  }

  @Test
  void aBalanceWithAnInflightExpiryWritesIt() {
    withJson(
        BalanceMapper.toResponse(balance(Instant.parse("2026-03-04T05:06:07Z"))),
        json ->
            assertThat(json.get("inflight_expires_at").asString())
                .isEqualTo("2026-03-04T05:06:07Z"));
  }

  @Test
  void aTransactionOmitsItsUnsetDatesAndWritesItsSetOnes() {
    withJson(
        TransactionMapper.toResponse(transaction(null, Instant.parse("2026-05-06T07:08:09Z"))),
        json -> {
          assertThat(json.has("scheduled_for")).isFalse();
          assertThat(json.has("inflight_commit_date")).isFalse();
          assertThat(json.get("inflight_expiry_date").asString()).isEqualTo("2026-05-06T07:08:09Z");
          assertThat(json.get("effective_date").asString()).isEqualTo("2026-01-02T09:04:05Z");
        });
  }

  /** Any other response type: a null date is omitted without a per-field annotation. */
  record OtherResponse(String id, @Nullable Instant lastUsedAt, Instant createdAt) {}

  @Test
  void anyResponseOmitsANullDate() {
    withJson(
        new OtherResponse("k_1", null, CREATED),
        json -> {
          assertThat(json.has("last_used_at")).isFalse();
          assertThat(json.get("created_at").asString()).isEqualTo("2026-01-02T09:04:05Z");
        });
  }

  private void withJson(Object response, Consumer<JsonNode> check) {
    runner.run(context -> {
      JsonMapper mapper = context.getBean(JsonMapper.class);
      check.accept(mapper.readTree(mapper.writeValueAsString(response)));
    });
  }

  private static Balance balance(@Nullable Instant inflightExpiresAt) {
    return new Balance(
        "bln_1",
        "ldg_1",
        null,
        null,
        "USD",
        null,
        BigInteger.ZERO,
        BigInteger.ZERO,
        BigInteger.ZERO,
        BigInteger.ZERO,
        BigInteger.ZERO,
        BigInteger.ZERO,
        1,
        false,
        "FIFO",
        inflightExpiresAt,
        CREATED,
        Map.of(),
        null);
  }

  private static Transaction transaction(
      @Nullable Instant scheduledFor, @Nullable Instant inflightExpiryDate) {
    return new Transaction(
        "txn_1",
        null,
        BigDecimal.ONE,
        "1",
        BigInteger.ONE,
        1,
        null,
        "bln_a",
        "bln_b",
        "ref_1",
        "USD",
        null,
        TransactionStatus.values()[0],
        null,
        false,
        true,
        false,
        false,
        CREATED,
        CREATED,
        scheduledFor,
        inflightExpiryDate,
        null,
        Map.of());
  }
}
