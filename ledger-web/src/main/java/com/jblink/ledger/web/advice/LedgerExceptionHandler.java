package com.jblink.ledger.web.advice;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.FilterValidationException;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.PayloadTooLargeException;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.web.filter.RequestIdFilter;
import com.jblink.ledger.web.validation.ValidationEnvelope;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.hibernate.validator.engine.HibernateConstraintViolation;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingPathVariableException;
import org.springframework.web.bind.MissingRequestValueException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * The single translation of failures into the Jblink error envelope (06 §2). Codes come from the
 * exception type, never from message text (D-3). Unexpected exceptions become {@code GEN_INTERNAL}
 * with the fixed message {@code "internal server error"}; the cause is logged with the request ID.
 * It is the only advice (an ArchUnit rule): a controller annotated {@link ErrorShape} gets its
 * ledger errors in the bare (hooks) or nested (backup) shape of 06 §1 instead of the standard one.
 */
@RestControllerAdvice
public class LedgerExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(LedgerExceptionHandler.class);

  /** Hooks (06 §1): a body that cannot be read as a hook. */
  static final String INVALID_HOOK_DATA = "invalid hook data";

  @ExceptionHandler(LedgerException.class)
  ResponseEntity<Map<String, Object>> ledger(LedgerException e, HttpServletRequest request) {
    ErrorShape.@Nullable Shape shape = shapeOf(request);
    // The backup service has already logged its cause with the request ID.
    if (e.code().status() >= 500 && shape != ErrorShape.Shape.NESTED) {
      log.error(
          "request failed with {} [request_id={}]",
          e.code(),
          RequestIdFilter.requestId(request),
          e);
    }
    ResponseEntity.BodyBuilder response = ResponseEntity.status(e.code().status());
    if (e instanceof ResourceLockedException) {
      // 04 §2: nothing was persisted, so the client may retry the identical request at once.
      response.header(HttpHeaders.RETRY_AFTER, "1");
    }
    if (shape == ErrorShape.Shape.BARE) {
      return response.body(
          ErrorEnvelope.bare(e.code(), ErrorEnvelope.clientMessage(e), e.details()));
    }
    if (shape == ErrorShape.Shape.NESTED) {
      return response.body(
          ErrorEnvelope.nested(e.code(), ErrorEnvelope.clientMessage(e), e.details()));
    }
    return response.body(ErrorEnvelope.of(e));
  }

  /** The {@link ErrorShape} of the controller handling {@code request}, if it declares one. */
  private static ErrorShape.@Nullable Shape shapeOf(HttpServletRequest request) {
    if (!(request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE)
        instanceof HandlerMethod handler)) {
      return null;
    }
    @Nullable ErrorShape shape = handler.getBeanType().getAnnotation(ErrorShape.class);
    return shape == null ? null : shape.value();
  }

  /** 05 §13.1: the filter problems go in both the legacy {@code errors} key and {@code details}. */
  @ExceptionHandler(FilterValidationException.class)
  ResponseEntity<Map<String, Object>> invalidFilter(FilterValidationException e) {
    return ResponseEntity.status(e.code().status())
        .body(ErrorEnvelope.legacyErrors(e.code(), e.getMessage(), e.problems(), e.problems()));
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  ResponseEntity<Map<String, Object>> invalidBody(MethodArgumentNotValidException e) {
    ValidationEnvelope envelope = envelopeOf(e.getParameter(), e.getBindingResult());
    ErrorCode declared = envelope == null ? ErrorCode.GEN_VALIDATION_ERROR : envelope.code();
    ErrorCode code = payloadCode(e.getBindingResult(), declared);
    Map<String, String> errors = fieldErrors(e.getBindingResult());
    String message = summary(errors);
    Map<String, Object> body =
        envelope != null && envelope.legacyErrorsKey()
            ? ErrorEnvelope.legacyErrors(code, message, errors, errors)
            : ErrorEnvelope.standard(code, message, errors);
    return ResponseEntity.status(code.status()).body(body);
  }

  @ExceptionHandler(HandlerMethodValidationException.class)
  ResponseEntity<Map<String, Object>> invalidParameters(HandlerMethodValidationException e) {
    Map<String, String> errors = new TreeMap<>();
    e.getParameterValidationResults()
        .forEach(result ->
            errors.merge(
                snakeCase(parameterName(result.getMethodParameter())),
                result.getResolvableErrors().stream()
                    .map(error -> String.valueOf(error.getDefaultMessage()))
                    .collect(Collectors.joining(", ")),
                (a, b) -> a + ", " + b));
    return validation(errors);
  }

  @ExceptionHandler(ConstraintViolationException.class)
  ResponseEntity<Map<String, Object>> constraintViolation(ConstraintViolationException e) {
    Map<String, String> errors = new TreeMap<>();
    for (ConstraintViolation<?> violation : e.getConstraintViolations()) {
      errors.merge(
          snakeCase(lastNode(violation.getPropertyPath().toString())),
          violation.getMessage(),
          (a, b) -> a + ", " + b);
    }
    return validation(errors);
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<Map<String, Object>> unreadable(
      HttpMessageNotReadableException e, HttpServletRequest request) {
    if (shapeOf(request) == ErrorShape.Shape.BARE) {
      return ResponseEntity.status(ErrorCode.HOOK_INVALID.status())
          .body(ErrorEnvelope.bare(ErrorCode.HOOK_INVALID, INVALID_HOOK_DATA, null));
    }
    // A body cut off by RequestSizeLimitFilter surfaces here, wrapped by the JSON parser.
    for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
      if (cause instanceof PayloadTooLargeException tooLarge) {
        return respond(tooLarge.code(), tooLarge.getMessage());
      }
    }
    // The parser's own text names Java types; never echo it (06 §1).
    return respond(ErrorCode.GEN_MALFORMED_REQUEST, "malformed request body");
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ResponseEntity<Map<String, Object>> unsupportedMediaType() {
    return respond(ErrorCode.GEN_MALFORMED_REQUEST, "unsupported content type");
  }

  @ExceptionHandler({
    MissingServletRequestParameterException.class,
    MissingPathVariableException.class,
    MissingServletRequestPartException.class
  })
  ResponseEntity<Map<String, Object>> missingParameter(Exception e) {
    String name =
        switch (e) {
          case MissingServletRequestParameterException m -> m.getParameterName();
          case MissingPathVariableException m -> m.getVariableName();
          case MissingServletRequestPartException m -> m.getRequestPartName();
          default -> "parameter";
        };
    return respond(ErrorCode.GEN_MISSING_PARAMETER, "missing required parameter: " + name);
  }

  @ExceptionHandler(MissingRequestValueException.class)
  ResponseEntity<Map<String, Object>> missingValue() {
    return respond(ErrorCode.GEN_MISSING_PARAMETER, "missing required request value");
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  ResponseEntity<Map<String, Object>> typeMismatch(MethodArgumentTypeMismatchException e) {
    return respond(ErrorCode.GEN_BAD_REQUEST, "invalid value for parameter: " + e.getName());
  }

  @ExceptionHandler({
    NoResourceFoundException.class,
    NoHandlerFoundException.class,
    HttpRequestMethodNotSupportedException.class
  })
  ResponseEntity<Map<String, Object>> noRoute() {
    // Gin, and so Jblink, answers an unknown method on a known path with 404 as well.
    return respond(ErrorCode.GEN_NOT_FOUND, "resource not found");
  }

  @ExceptionHandler(MaxUploadSizeExceededException.class)
  ResponseEntity<Map<String, Object>> uploadTooLarge() {
    return respond(ErrorCode.GEN_PAYLOAD_TOO_LARGE, "upload exceeds the maximum allowed size");
  }

  @ExceptionHandler(OptimisticLockingFailureException.class)
  ResponseEntity<Map<String, Object>> optimisticLock() {
    return respond(
        ErrorCode.GEN_CONFLICT, "the resource was modified concurrently; retry the request");
  }

  /** Let Spring Security's entry point and access-denied handler answer these. */
  @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
  void security(RuntimeException e) {
    throw e;
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<Map<String, Object>> unexpected(Exception e, HttpServletRequest request) {
    if (e instanceof ErrorResponse spring) {
      HttpStatusCode status = spring.getStatusCode();
      if (status.is4xxClientError()) {
        return respond(ErrorCode.GEN_BAD_REQUEST, "bad request");
      }
    }
    log.error("unhandled exception [request_id={}]", RequestIdFilter.requestId(request), e);
    return respond(ErrorCode.GEN_INTERNAL, ErrorEnvelope.INTERNAL_MESSAGE);
  }

  private static ResponseEntity<Map<String, Object>> respond(ErrorCode code, String message) {
    return ResponseEntity.status(code.status()).body(ErrorEnvelope.standard(code, message, null));
  }

  private static ResponseEntity<Map<String, Object>> validation(Map<String, String> errors) {
    ErrorCode code = ErrorCode.GEN_VALIDATION_ERROR;
    return ResponseEntity.status(code.status())
        .body(ErrorEnvelope.standard(code, summary(errors), errors));
  }

  private static @Nullable ValidationEnvelope envelopeOf(
      MethodParameter parameter, BindingResult result) {
    ValidationEnvelope envelope =
        parameter.getParameterType().getAnnotation(ValidationEnvelope.class);
    Object target = result.getTarget();
    if (envelope == null && target != null) {
      envelope = target.getClass().getAnnotation(ValidationEnvelope.class);
    }
    return envelope;
  }

  /**
   * A validator may pick the response code itself by attaching an {@link ErrorCode} as the
   * violations' dynamic payload (for example {@code TXN_INVALID_AMOUNT}); otherwise the envelope's
   * code applies.
   */
  private static ErrorCode payloadCode(BindingResult result, ErrorCode declared) {
    for (ObjectError error : result.getAllErrors()) {
      try {
        ConstraintViolation<?> violation = error.unwrap(ConstraintViolation.class);
        HibernateConstraintViolation<?> hibernate =
            violation.unwrap(HibernateConstraintViolation.class);
        ErrorCode code = hibernate.getDynamicPayload(ErrorCode.class);
        if (code != null) {
          return code;
        }
      } catch (IllegalArgumentException | jakarta.validation.ValidationException notAViolation) {
        // A binding error, or a violation from another provider: keep the declared code.
      }
    }
    return declared;
  }

  /** Field (snake_case, as in the JSON) to message, sorted so the output is stable. */
  private static Map<String, String> fieldErrors(BindingResult result) {
    Map<String, String> errors = new TreeMap<>();
    for (FieldError error : result.getFieldErrors()) {
      errors.merge(
          snakeCase(error.getField()),
          String.valueOf(error.getDefaultMessage()),
          (a, b) -> a + ", " + b);
    }
    result
        .getGlobalErrors()
        .forEach(error ->
            errors.merge(
                "request", String.valueOf(error.getDefaultMessage()), (a, b) -> a + ", " + b));
    return errors;
  }

  /** Jblink's (ozzo-validation) message form: {@code "a: msg; b: msg."}. */
  private static String summary(Map<String, String> errors) {
    if (errors.isEmpty()) {
      return "validation failed";
    }
    List<String> parts =
        errors.entrySet().stream().map(en -> en.getKey() + ": " + en.getValue()).toList();
    return String.join("; ", parts) + ".";
  }

  private static String parameterName(MethodParameter parameter) {
    String name = parameter.getParameterName();
    return name == null ? "arg" + parameter.getParameterIndex() : name;
  }

  private static String lastNode(String path) {
    int dot = path.lastIndexOf('.');
    return dot < 0 ? path : path.substring(dot + 1);
  }

  private static String snakeCase(String name) {
    return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
  }
}
