package com.jblink.ledger.security.filter;

import com.jblink.ledger.security.context.LedgerAuthentication;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * API-11, port of Jblink {@code injectAPIKeyToMetadata}: a POST JSON object body from an
 * authenticated caller gets {@code meta_data.JBLINK_GENERATED_BY = <spiffe id>}, so one can see
 * which service wrote a record (ADR 0005). A missing or non-object {@code meta_data} is replaced; a
 * body that is not a JSON object is passed on unchanged. Anonymous requests (only with {@code
 * ledger.security.secure=false}) are never stamped. Runs after authorization.
 */
public final class GeneratedByFilter extends OncePerRequestFilter {

  public static final String GENERATED_BY = "JBLINK_GENERATED_BY";

  /**
   * Numbers keep their exact value: a decimal never passes through {@code double} (AM-6). A decimal
   * is written as {@link java.math.BigDecimal#toString()}, so an exponent stays an exponent ({@code
   * 1e1000} becomes {@code 1E+1000}, not a thousand digits the controllers would then refuse as
   * malformed instead of validating it).
   */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<String> by = generatedBy();
    if (by.isEmpty() || !"POST".equals(request.getMethod()) || isForm(request)) {
      chain.doFilter(request, response);
      return;
    }
    byte[] body = request.getInputStream().readAllBytes();
    boolean metadataUpdate = request.getRequestURI().endsWith("/metadata");
    chain.doFilter(new BodyRequest(request, stamp(body, by.get(), metadataUpdate)), response);
  }

  /**
   * A multipart or URL-encoded form (the reconciliation upload, ticket 35) is never a JSON object:
   * it is passed on unread, so an upload is neither buffered in memory nor consumed before the
   * multipart parser sees it.
   */
  private static boolean isForm(HttpServletRequest request) {
    String type = request.getContentType();
    if (type == null) {
      return false;
    }
    String lower = type.toLowerCase(java.util.Locale.ROOT);
    return lower.startsWith("multipart/") || lower.startsWith("application/x-www-form-urlencoded");
  }

  static byte[] stamp(byte[] body, String generatedBy) {
    return stamp(body, generatedBy, false);
  }

  /**
   * Adds {@link #GENERATED_BY} to the body's {@code meta_data}. On a metadata update ({@code
   * .../metadata}) a body without a {@code meta_data} object is left as sent, so the endpoint still
   * refuses it as malformed instead of accepting an update the caller never asked for.
   */
  static byte[] stamp(byte[] body, String generatedBy, boolean metadataUpdate) {
    if (body.length == 0) {
      return body;
    }
    try {
      JsonNode tree = JSON.readTree(body);
      if (!(tree instanceof ObjectNode object)) {
        return body;
      }
      if (metadataUpdate && !(object.get("meta_data") instanceof ObjectNode)) {
        return body;
      }
      ObjectNode meta =
          object.get("meta_data") instanceof ObjectNode existing
              ? existing
              : JSON.createObjectNode();
      meta.put(GENERATED_BY, generatedBy);
      object.set("meta_data", meta);
      return JSON.writeValueAsBytes(object);
    } catch (JacksonException e) {
      return body;
    }
  }

  /** The SPIFFE ID of the authenticated caller. */
  private static Optional<String> generatedBy() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    return auth instanceof LedgerAuthentication l ? Optional.of(l.spiffeId()) : Optional.empty();
  }

  /** The request with its body replaced, and its length headers to match. */
  private static final class BodyRequest extends HttpServletRequestWrapper {

    private final byte[] body;

    BodyRequest(HttpServletRequest request, byte[] body) {
      super(request);
      this.body = body;
    }

    @Override
    public ServletInputStream getInputStream() {
      ByteArrayInputStream in = new ByteArrayInputStream(body);
      return new ServletInputStream() {
        @Override
        public int read() {
          return in.read();
        }

        @Override
        public int read(byte[] b, int off, int len) {
          return in.read(b, off, len);
        }

        @Override
        public boolean isFinished() {
          return in.available() == 0;
        }

        @Override
        public boolean isReady() {
          return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
          throw new UnsupportedOperationException("synchronous body only");
        }
      };
    }

    @Override
    public BufferedReader getReader() {
      String encoding = getCharacterEncoding();
      return new BufferedReader(
          new InputStreamReader(
              getInputStream(),
              encoding == null
                  ? StandardCharsets.UTF_8
                  : java.nio.charset.Charset.forName(encoding)));
    }

    @Override
    public int getContentLength() {
      return body.length;
    }

    @Override
    public long getContentLengthLong() {
      return body.length;
    }

    @Override
    public @Nullable String getHeader(String name) {
      return "content-length".equalsIgnoreCase(name)
          ? String.valueOf(body.length)
          : super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
      return "content-length".equalsIgnoreCase(name)
          ? Collections.enumeration(java.util.List.of(String.valueOf(body.length)))
          : super.getHeaders(name);
    }
  }
}
