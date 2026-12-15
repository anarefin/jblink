package com.jblink.ledger.integration.net;

import com.jblink.ledger.integration.net.OutboundUrlGuard.Target;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.AbstractClientHttpRequest;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;

/**
 * A {@link ClientHttpRequestFactory} for {@code RestClient} that sends every request through the 07
 * §10 SSRF guard (items 7/10): the URL is checked with {@link OutboundUrlGuard#check} when the
 * request executes, and the connection is pinned by {@link PinnedHttpClient} to the addresses the
 * guard approved, so a DNS answer that changes after the check cannot redirect it. Redirects are
 * returned as their 3xx status, never followed. A refused URL fails as an {@link IOException} whose
 * message never echoes the URL.
 *
 * <p>Item 8: the caller can hand {@code RestClient} only the URL's origin and pass the full URL as
 * the request attribute {@link #TARGET_ATTRIBUTE}, so the client's exception messages and
 * observation never see the path or query (which may hold a token). The attribute must have the
 * same origin as the request URI.
 *
 * <p>{@code timeout} bounds the whole exchange (connect, TLS, head and body).
 */
public final class PinnedClientHttpRequestFactory implements ClientHttpRequestFactory {

  /** The request attribute holding the full target {@link URI} (item 8). */
  public static final String TARGET_ATTRIBUTE =
      PinnedClientHttpRequestFactory.class.getName() + ".target";

  private final OutboundUrlGuard guard;
  private final PinnedHttpClient client;
  private final Duration timeout;

  public PinnedClientHttpRequestFactory(
      OutboundUrlGuard guard, PinnedHttpClient client, Duration timeout) {
    this.guard = guard;
    this.client = client;
    this.timeout = timeout;
  }

  @Override
  public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) {
    return new PinnedRequest(uri, httpMethod);
  }

  /** The reason a URL was refused, without the URL. */
  public static final class RefusedUrlException extends IOException {

    private static final long serialVersionUID = 1L;

    RefusedUrlException(OutboundUrlGuard.RejectedException cause) {
      super("outbound URL refused: " + cause.getMessage());
    }
  }

  private final class PinnedRequest extends AbstractClientHttpRequest {

    private final URI uri;
    private final HttpMethod method;
    private final ByteArrayOutputStream body = new ByteArrayOutputStream();

    PinnedRequest(URI uri, HttpMethod method) {
      this.uri = uri;
      this.method = method;
    }

    @Override
    public HttpMethod getMethod() {
      return method;
    }

    @Override
    public URI getURI() {
      return uri;
    }

    @Override
    protected OutputStream getBodyInternal(HttpHeaders headers) {
      return body;
    }

    @Override
    protected ClientHttpResponse executeInternal(HttpHeaders headers) throws IOException {
      long deadline = System.nanoTime() + timeout.toNanos();
      Target target;
      try {
        target = guard.check(fullTarget().toString());
      } catch (OutboundUrlGuard.RejectedException e) {
        throw new RefusedUrlException(e);
      }
      Map<String, String> flat = new LinkedHashMap<>();
      headers.forEach((name, values) -> flat.put(name, String.join(", ", values)));
      byte[] bytes = body.toByteArray();
      boolean hasBody =
          bytes.length > 0 || HttpMethod.POST.equals(method) || HttpMethod.PUT.equals(method);
      return new PinnedResponse(
          client.send(method.name(), target, flat, hasBody ? bytes : null, deadline));
    }

    private URI fullTarget() throws IOException {
      if (!(getAttributes().get(TARGET_ATTRIBUTE) instanceof URI full)) {
        return uri;
      }
      if (!OutboundUrlGuard.origin(full).equals(OutboundUrlGuard.origin(uri))) {
        throw new IOException("the target attribute does not match the request origin");
      }
      return full;
    }
  }

  private static final class PinnedResponse implements ClientHttpResponse {

    private final PinnedHttpClient.Response response;

    PinnedResponse(PinnedHttpClient.Response response) {
      this.response = response;
    }

    @Override
    public HttpStatusCode getStatusCode() {
      return HttpStatusCode.valueOf(response.status());
    }

    @Override
    public String getStatusText() {
      return "";
    }

    @Override
    public HttpHeaders getHeaders() {
      HttpHeaders headers = new HttpHeaders();
      response.headers().forEach(headers::add);
      return headers;
    }

    @Override
    public InputStream getBody() {
      return response.body();
    }

    @Override
    public void close() {
      try {
        response.close();
      } catch (IOException ignored) {
        // the connection is gone either way
      }
    }
  }
}
