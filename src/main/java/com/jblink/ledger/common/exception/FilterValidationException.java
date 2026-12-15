package com.jblink.ledger.common.exception;

import com.jblink.ledger.common.filter.FilterProblem;
import java.util.List;

/**
 * A refused filter or list request (05 §13): {@code GEN_VALIDATION_ERROR}, answered with the
 * problems in both the legacy {@code errors} key and {@code error_detail.details}.
 */
public class FilterValidationException extends ValidationException {

  /** Jblink's message when the GET query filters are refused. */
  public static final String INVALID_PARAMETERS = "invalid filter parameters";

  private final transient List<FilterProblem> problems;

  public FilterValidationException(String message, List<FilterProblem> problems) {
    super(ErrorCode.GEN_VALIDATION_ERROR, message, List.copyOf(problems));
    this.problems = List.copyOf(problems);
  }

  /** One problem, with its own text as the message. */
  public static FilterValidationException of(String param, String message) {
    return new FilterValidationException(message, List.of(new FilterProblem(param, message)));
  }

  public List<FilterProblem> problems() {
    return problems;
  }
}
