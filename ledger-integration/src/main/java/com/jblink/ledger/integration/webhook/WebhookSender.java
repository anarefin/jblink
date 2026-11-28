package com.jblink.ledger.integration.webhook;

import com.jblink.ledger.service.WebhookTransport;
import com.jblink.ledger.service.config.WebhookProperties;
import com.jblink.ledger.service.model.WebhookTarget;
import java.net.URI;
import java.net.http.HttpClient;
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
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Posts webhooks (08 §1; Blnk {@code processHTTP}) through Spring {@code RestClient} on the JDK
 * {@code HttpClient}, connect timeout 5 s and read timeout 30 s ({@code ledger.webhook.*}).
 *
 * <p>Headers: the target's custom {@code webhook_headers} first, then {@code Content-Type:
 * application/json}, {@code X-Blnk-Timestamp} and {@code X-Blnk-Signature} (07 §9), so a custom
 * header can never replace the signature. Without a secret the delivery goes unsigned, as in Blnk,
 * with a warning. Any status is returned to the caller; only an I/O error or timeout throws.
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
  private final HttpClient http;
  private final RestClient.Builder builder;
  private final ConcurrentMap<Duration, RestClient> byReadTimeout = new ConcurrentHashMap<>();

  public WebhookSender(RestClient.Builder builder, WebhookProperties properties, Clock clock) {
    this.http = HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build();
    this.builder = builder.clone();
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
    return signed(client, url, body, secret, customHeaders)
        .exchange((request, response) -> response.getStatusCode().value());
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
    return signed(timed, url, body, secret, customHeaders)
        .exchange((request, response) ->
            new Answer(
                response.getStatusCode().value(),
                new String(
                    response.getBody().readNBytes(MAX_ANSWER_BYTES), StandardCharsets.UTF_8)));
  }

  private RestClient.RequestBodySpec signed(
      RestClient on,
      String url,
      String body,
      @Nullable String secret,
      Map<String, String> customHeaders) {
    long timestamp = clock.instant().getEpochSecond();
    RestClient.RequestBodySpec spec =
        on.post()
            .uri(URI.create(url))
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

  private RestClient clientFor(Duration readTimeout) {
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
    factory.setReadTimeout(readTimeout);
    return builder.clone().requestFactory(factory).build();
  }
}
