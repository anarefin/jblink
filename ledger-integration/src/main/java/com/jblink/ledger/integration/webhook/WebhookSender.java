package com.jblink.ledger.integration.webhook;

import com.jblink.ledger.integration.net.OriginOnlyObservationConvention;
import com.jblink.ledger.integration.net.OutboundSendException;
import com.jblink.ledger.integration.net.OutboundUrlGuard;
import com.jblink.ledger.integration.net.PinnedClientHttpRequestFactory;
import com.jblink.ledger.integration.net.PinnedHttpClient;
import com.jblink.ledger.service.WebhookTransport;
import com.jblink.ledger.service.config.WebhookProperties;
import com.jblink.ledger.service.model.WebhookTarget;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Posts webhooks (08 §1; Jblink {@code processHTTP}) through Spring {@code RestClient}, connect
 * timeout 5 s, and the read timeout (30 s, {@code ledger.webhook.*}) bounding the whole exchange.
 *
 * <p>Every POST goes through the 07 §10 SSRF guard (items 7/10): the tenant's URL must be http(s)
 * and every address its host resolves to must be public; the connection is pinned to those
 * addresses ({@link PinnedClientHttpRequestFactory}) and redirects are never followed. The client
 * observation records only the URL's origin ({@link OriginOnlyObservationConvention}, item 8):
 * {@code RestClient} is given only the origin, the full URL travels as a request attribute to the
 * pinned request factory, and a failure is rethrown as an {@link OutboundSendException} naming the
 * origin and the failure's kind, without a cause. So neither the span, its error, a log line nor a
 * stored failure reason ever holds the path or query, which may carry a token.
 *
 * <p>Headers: the target's custom {@code webhook_headers} first, then {@code Content-Type:
 * application/json}, {@code X-Jblink-Timestamp} and {@code X-Jblink-Signature} (07 §9), so a custom
 * header can never replace the signature. Without a secret the delivery goes unsigned, as in
 * Jblink, with a warning. Any status is returned to the caller; only an I/O error, a refused URL or
 * a timeout throws.
 *
 * <p>{@link #post(String, String, String, Map)} is the general signed POST the hook caller (ticket
 * 27) reuses; {@link #post(String, String, String, Map, Duration)} is the same POST within a
 * caller's own read timeout, returning the start of the answer's body as well.
 */
public class WebhookSender implements WebhookTransport {

  private static final Logger log = LoggerFactory.getLogger(WebhookSender.class);

  /** At most this many distinct read timeouts get a cached client; others build one per call. */
  static final int MAX_CACHED_CLIENTS = 64;

  /** How much of an answer's body {@link #post(String, String, String, Map, Duration)} reads. */
  public static final int MAX_ANSWER_BYTES = 64 * 1024;

  /**
   * One answer.
   *
   * @param body at most {@link #MAX_ANSWER_BYTES} of the body, as UTF-8
   */
  public record Answer(int status, String body) {}

  private final RestClient client;
  private final Clock clock;
  private final OutboundUrlGuard guard;
  private final PinnedHttpClient http;
  private final RestClient.Builder builder;
  private final ConcurrentMap<Duration, RestClient> byReadTimeout = new ConcurrentHashMap<>();

  public WebhookSender(
      RestClient.Builder builder,
      WebhookProperties properties,
      Clock clock,
      OutboundUrlGuard guard) {
    this.guard = guard;
    this.http = PinnedHttpClient.withDefaultTls(properties.connectTimeout());
    this.builder = builder.clone().observationConvention(new OriginOnlyObservationConvention());
    this.client = clientFor(properties.readTimeout());
    this.clock = clock;
  }

  @Override
  public int post(WebhookTarget target, String body) {
    if (target.secret() == null) {
      log.warn("webhook of tenant {} sent unsigned: no webhook_secret is set", target.tenantId());
    }
    return post(target.url(), body, target.secret(), target.headers());
  }

  /**
   * POSTs {@code body} to {@code url}, signed with {@code secret} when there is one.
   *
   * @return the response status
   */
  public int post(
      String url, String body, @Nullable String secret, Map<String, String> customHeaders) {
    URI target = uri(url);
    try {
      return signed(client, target, body, secret, customHeaders)
          .exchange((request, response) -> response.getStatusCode().value());
    } catch (RestClientException | IllegalStateException e) {
      throw new OutboundSendException(target, e);
    }
  }

  /**
   * {@link #post(String, String, String, Map)} with its own {@code readTimeout} (a hook's {@code
   * timeout}, ticket 27).
   *
   * @return the status and the start of the body
   */
  public Answer post(
      String url,
      String body,
      @Nullable String secret,
      Map<String, String> customHeaders,
      Duration readTimeout) {
    RestClient timed = byReadTimeout.get(readTimeout);
    if (timed == null) {
      timed =
          byReadTimeout.size() < MAX_CACHED_CLIENTS
              ? byReadTimeout.computeIfAbsent(readTimeout, this::clientFor)
              : clientFor(readTimeout);
    }
    URI target = uri(url);
    try {
      return signed(timed, target, body, secret, customHeaders)
          .exchange((request, response) ->
              new Answer(
                  response.getStatusCode().value(),
                  new String(
                      response.getBody().readNBytes(MAX_ANSWER_BYTES), StandardCharsets.UTF_8)));
    } catch (RestClientException | IllegalStateException e) {
      throw new OutboundSendException(target, e);
    }
  }

  private RestClient.RequestBodySpec signed(
      RestClient on,
      URI target,
      String body,
      @Nullable String secret,
      Map<String, String> customHeaders) {
    long timestamp = clock.instant().getEpochSecond();
    RestClient.RequestBodySpec spec =
        on.post()
            .uri(URI.create(OutboundUrlGuard.origin(target)))
            .attribute(PinnedClientHttpRequestFactory.TARGET_ATTRIBUTE, target)
            .headers(h -> {
              customHeaders.forEach(h::set);
              h.setContentType(MediaType.APPLICATION_JSON);
              if (secret != null) {
                h.set(WebhookSigner.TIMESTAMP_HEADER, Long.toString(timestamp));
                h.set(WebhookSigner.SIGNATURE_HEADER, WebhookSigner.sign(secret, timestamp, body));
              }
            });
    spec.body(body);
    return spec;
  }

  /** The URL as an absolute URI with a host; a malformed one fails without echoing it. */
  private static URI uri(String url) {
    try {
      URI uri = URI.create(url.strip());
      if (uri.getScheme() != null && uri.getHost() != null) {
        return uri;
      }
    } catch (IllegalArgumentException e) {
      // fall through
    }
    throw new IllegalArgumentException("invalid outbound URL");
  }

  private RestClient clientFor(Duration readTimeout) {
    return builder
        .clone()
        .requestFactory(new PinnedClientHttpRequestFactory(guard, http, readTimeout))
        .build();
  }
}
