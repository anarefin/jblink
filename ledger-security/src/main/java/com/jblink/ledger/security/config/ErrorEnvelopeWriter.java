package com.jblink.ledger.security.config;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes 401 and 403 in the Blnk error envelope (06 §2), for the entry point and the access-denied
 * handler. Ticket 03/04 refine the codes (invalid or expired key, bearer token) once the
 * authentication filters exist.
 */
final class ErrorEnvelopeWriter {

  static final String AUTHENTICATION_REQUIRED = "authentication required";
  static final String INSUFFICIENT_PERMISSIONS = "insufficient permissions";

  private final JsonMapper json;

  ErrorEnvelopeWriter(JsonMapper json) {
    this.json = json;
  }

  AuthenticationEntryPoint entryPoint() {
    return (request, response, e) ->
        write(response, ErrorCode.AUTH_MISSING_API_KEY, AUTHENTICATION_REQUIRED);
  }

  AccessDeniedHandler accessDeniedHandler() {
    return (request, response, e) ->
        write(response, ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS, INSUFFICIENT_PERMISSIONS);
  }

  private void write(HttpServletResponse response, ErrorCode code, String message)
      throws IOException {
    response.setStatus(code.status());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    json.writeValue(response.getOutputStream(), ErrorEnvelope.standard(code, message, null));
  }
}
