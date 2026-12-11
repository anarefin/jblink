package com.jblink.ledger.web.advice;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.web.filter.RequestIdFilter;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Replaces Boot's {@code BasicErrorController}: failures that never reach Spring MVC (an exception
 * thrown by a servlet filter, a status set by the container) are dispatched to {@code /error} and
 * answered in the same Jblink envelope as everything else (06 §1).
 */
@RestController
public class LedgerErrorController implements ErrorController {

  private static final Logger log = LoggerFactory.getLogger(LedgerErrorController.class);

  @RequestMapping("${server.error.path:/error}")
  ResponseEntity<Map<String, Object>> error(HttpServletRequest request) {
    Object thrown = request.getAttribute(RequestDispatcher.ERROR_EXCEPTION);
    for (Throwable t = thrown instanceof Throwable e ? e : null; t != null; t = t.getCause()) {
      if (t instanceof LedgerException ledger) {
        return ResponseEntity.status(ledger.code().status()).body(ErrorEnvelope.of(ledger));
      }
    }
    ErrorCode code = codeFor(request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE));
    String message;
    if (code == ErrorCode.GEN_INTERNAL) {
      message = ErrorEnvelope.INTERNAL_MESSAGE;
      if (thrown instanceof Throwable cause) {
        log.error(
            "unhandled exception outside MVC [request_id={}]",
            RequestIdFilter.requestId(request),
            cause);
      }
    } else {
      message = code == ErrorCode.GEN_NOT_FOUND ? "resource not found" : "request failed";
    }
    return ResponseEntity.status(code.status()).body(ErrorEnvelope.standard(code, message, null));
  }

  private static ErrorCode codeFor(Object status) {
    int value = status instanceof Integer i ? i : 500;
    return switch (value) {
      case 401 -> ErrorCode.AUTH_MISSING_PRINCIPAL;
      case 403 -> ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS;
      // Gin, and so Jblink, answers an unknown method on a known path with 404.
      case 404, 405 -> ErrorCode.GEN_NOT_FOUND;
      case 413 -> ErrorCode.GEN_PAYLOAD_TOO_LARGE;
      case 429 -> ErrorCode.GEN_RATE_LIMITED;
      default -> value >= 400 && value < 500 ? ErrorCode.GEN_BAD_REQUEST : ErrorCode.GEN_INTERNAL;
    };
  }
}
