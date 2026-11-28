package com.jblink.ledger.security.filter;

import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.service.model.Caller;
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
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * API-11, port of Blnk {@code injectAPIKeyToMetadata}: a POST JSON object body sent with an API key
 * gets {@code meta_data.BLNK_GENERATED_BY = <api_key_id>}, so the tenant can see which key wrote a
 * record. A missing or non-object {@code meta_data} is replaced; a body that is not a JSON object
 * is passed on unchanged. Master-key requests are never stamped. Runs after authorization.
 */
public final class GeneratedByFilter extends OncePerRequestFilter {

  public static final String GENERATED_BY = "BLNK_GENERATED_BY";

  /** Numbers keep their exact text: a decimal never passes through {@code double} (AM-6). */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
          .build();

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<Caller.ApiKey> key = apiKey();
    if (key.isEmpty() || !"POST".equals(request.getMethod())) {
      chain.doFilter(request, response);
      return;
    }
    byte[] body = request.getInputStream().readAllBytes();
    chain.doFilter(new BodyRequest(request, stamp(body, key.get().apiKeyId())), response);
  }

  static byte[] stamp(byte[] body, String apiKeyId) {
    if (body.length == 0) {
      return body;
    }
    try {
      JsonNode tree = JSON.readTree(body);
      if (!(tree instanceof ObjectNode object)) {
        return body;
      }
      ObjectNode meta =
          object.get("meta_data") instanceof ObjectNode existing
              ? existing
              : JSON.createObjectNode();
      meta.put(GENERATED_BY, apiKeyId);
      object.set("meta_data", meta);
      return JSON.writeValueAsBytes(object);
    } catch (JacksonException e) {
      return body;
    }
  }

  private static Optional<Caller.ApiKey> apiKey() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth instanceof LedgerAuthentication l
        && l.caller().orElse(null) instanceof Caller.ApiKey key) {
      return Optional.of(key);
    }
    return Optional.empty();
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
