package com.jblink.ledger.web.mapper;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.model.BalanceMonitor;
import com.jblink.ledger.service.model.BalanceMonitorPatch;
import com.jblink.ledger.service.model.NewBalanceMonitor;
import com.jblink.ledger.web.dto.request.CreateBalanceMonitorRequest;
import com.jblink.ledger.web.dto.response.BalanceMonitorResponse;
import com.jblink.ledger.web.validation.CreateBalanceMonitorValidator;
import java.math.BigDecimal;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Balance-monitor DTOs to and from service models (hand-written: small records). */
public final class BalanceMonitorMapper {

  private BalanceMonitorMapper() {}

  /** A request that passed {@link com.jblink.ledger.web.validation.ValidCreateBalanceMonitor}. */
  public static NewBalanceMonitor toModel(CreateBalanceMonitorRequest request) {
    CreateBalanceMonitorRequest.Condition c =
        Objects.requireNonNull(request.condition(), "condition");
    BigDecimal value = c.value();
    String trigger = request.trigger();
    return new NewBalanceMonitor(
        Objects.requireNonNull(request.balanceId(), "balance_id").strip(),
        Objects.requireNonNull(c.field(), "field"),
        Objects.requireNonNull(c.operator(), "operator"),
        value == null ? BigDecimal.ZERO : value,
        Objects.requireNonNull(c.precision(), "precision").longValueExact(),
        request.callBackUrl(),
        request.description(),
        trigger == null || trigger.isEmpty() ? null : trigger);
  }

  /**
   * {@code PUT /balance-monitors/{id}} read key by key, since presence matters (Jblink {@code
   * BalanceMonitor.UnmarshalJSON}): a {@code null} counts as absent; {@code description: ""} and
   * {@code value: 0} are real values.
   *
   * @throws ValidationException {@code GEN_VALIDATION_ERROR} for a body that is not an object, or a
   *     field of the wrong type or out of range
   */
  public static BalanceMonitorPatch toPatch(JsonNode body) {
    if (!body.isObject()) {
      throw invalid("request body must be a JSON object");
    }
    JsonNode condition = present(body, "condition");
    if (condition != null && !condition.isObject()) {
      throw invalid("condition must be an object");
    }
    JsonNode field = condition == null ? null : present(condition, "field");
    JsonNode operator = condition == null ? null : present(condition, "operator");
    JsonNode value = condition == null ? null : present(condition, "value");
    JsonNode precision = condition == null ? null : present(condition, "precision");
    JsonNode description = present(body, "description");
    BigDecimal threshold = value == null ? null : decimal(value, "value");
    if (threshold != null && !CreateBalanceMonitorValidator.isBoundedThreshold(threshold)) {
      throw invalid("value is out of range");
    }
    return new BalanceMonitorPatch(
        text(present(body, "balance_id"), "balance_id"),
        text(field, "field"),
        field != null,
        text(operator, "operator"),
        operator != null,
        threshold,
        threshold != null,
        precision == null ? null : precision(precision),
        text(description, "description"),
        description != null,
        text(present(body, "trigger"), "trigger"));
  }

  public static BalanceMonitorResponse toResponse(BalanceMonitor m) {
    return new BalanceMonitorResponse(
        m.monitorId(),
        m.balanceId(),
        m.description(),
        m.createdAt(),
        new BalanceMonitorResponse.Condition(
            new BigDecimal(m.condition().value().stripTrailingZeros().toPlainString()),
            m.condition().precision(),
            m.condition().preciseValue(),
            m.condition().field(),
            m.condition().operator()),
        m.trigger(),
        m.conditionState());
  }

  private static @Nullable JsonNode present(JsonNode node, String key) {
    JsonNode v = node.get(key);
    return v == null || v.isNull() ? null : v;
  }

  private static @Nullable String text(@Nullable JsonNode node, String name) {
    if (node == null) {
      return null;
    }
    if (!node.isString()) {
      throw invalid(name + " must be a string");
    }
    return node.asString();
  }

  private static BigDecimal decimal(JsonNode node, String name) {
    if (!node.isNumber()) {
      throw invalid(name + " must be a number");
    }
    return node.decimalValue();
  }

  /** 0 means "not sent" (Jblink); otherwise a positive integer scale. */
  private static long precision(JsonNode node) {
    BigDecimal p = decimal(node, "precision");
    if (Money.isBounded(p) && p.signum() == 0) {
      return 0;
    }
    if (!CreateBalanceMonitorValidator.isPositiveInteger(p)) {
      throw invalid("precision must be a positive integer");
    }
    return p.longValueExact();
  }

  private static ValidationException invalid(String message) {
    return new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, message);
  }
}
