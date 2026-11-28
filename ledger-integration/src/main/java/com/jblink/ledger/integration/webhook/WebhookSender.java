package com.jblink.ledger.integration.webhook;

import com.jblink.ledger.service.WebhookTransport;
import com.jblink.ledger.service.config.WebhookProperties;
import com.jblink.ledger.service.model.WebhookTarget;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.util.Map;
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
 * 27) reuses.
 */
public class WebhookSender implements WebhookTransport {

  private static final Logger log = LoggerFactory.getLogger(WebhookSender.class);

  private final RestClient client;
  private final Clock clock;

  public WebhookSender(RestClient.Builder builder, WebhookProperties properties, Clock clock) {
    HttpClient http = HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
    factory.setReadTimeout(properties.readTimeout());
    this.client = builder.clone().requestFactory(factory).build();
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
    long timestamp = clock.instant().getEpochSecond();
    return client
        .post()
        .uri(URI.create(url))
        .headers(h -> {
          customHeaders.forEach(h::set);
          h.setContentType(MediaType.APPLICATION_JSON);
          if (secret != null) {
            h.set(WebhookSigner.TIMESTAMP_HEADER, Long.toString(timestamp));
            h.set(WebhookSigner.SIGNATURE_HEADER, WebhookSigner.sign(secret, timestamp, body));
          }
        })
        .body(body)
        .exchange((request, response) -> response.getStatusCode().value());
  }
}
