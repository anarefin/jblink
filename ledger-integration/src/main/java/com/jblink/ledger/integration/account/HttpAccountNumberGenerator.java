package com.jblink.ledger.integration.account;

import com.jblink.ledger.service.AccountNumberGenerator;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Objects;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Blnk {@code applyExternalAccount} (08 §8): {@code GET http-service.url} with the configured
 * headers, through Spring {@code RestClient} on the JDK {@code HttpClient} (so the call gets the
 * client observation span), answered with {@code {account_number, bank_name}}. {@code timeout}
 * bounds the connect and the wait for the response; redirects are not followed; the body is capped
 * at {@value #MAX_BODY} bytes.
 *
 * <p>Why not the 07 §10 SSRF guard and {@code PinnedHttpClient} of ticket 35: they protect a fetch
 * of a <em>client-supplied</em> URL. This URL is operator configuration, the same trust level as
 * the database DSN, and a generator is typically an internal service on a private address, which
 * the guard's public-only address policy refuses by design. The URL is checked at startup instead
 * ({@link AccountNumberGenerationProperties}).
 *
 * <p>Neither the request nor the response body is ever logged, and no failure message carries
 * either: an account number is customer data.
 */
public class HttpAccountNumberGenerator implements AccountNumberGenerator {

  static final int MAX_BODY = 16 * 1024;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RestClient client;
  private final AccountNumberGenerationProperties properties;

  public HttpAccountNumberGenerator(
      RestClient.Builder builder, AccountNumberGenerationProperties properties) {
    this.properties = properties;
    HttpClient http =
        HttpClient.newBuilder()
            .connectTimeout(properties.httpService().timeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
    factory.setReadTimeout(properties.httpService().timeout());
    this.client = builder.clone().requestFactory(factory).build();
  }

  @Override
  public boolean enabled() {
    return properties.enableAutoGeneration();
  }

  @Override
  public Generated generate() {
    String url = Objects.requireNonNull(properties.httpService().url(), "http-service.url").strip();
    return client
        .get()
        .uri(URI.create(url))
        .headers(h -> {
          properties.httpService().headers().forEach(h::set);
          h.setAccept(List.of(MediaType.APPLICATION_JSON));
        })
        .exchange((request, response) -> {
          int status = response.getStatusCode().value();
          if (status < 200 || status > 299) {
            throw new IllegalStateException("account number generator answered " + status);
          }
          return parse(read(response.getBody()));
        });
  }

  private static byte[] read(InputStream body) throws IOException {
    byte[] bytes = body.readNBytes(MAX_BODY + 1);
    if (bytes.length > MAX_BODY) {
      throw new IllegalStateException(
          "account number generator answered more than " + MAX_BODY + " bytes");
    }
    return bytes;
  }

  /** No cause is kept: a parser message can quote the body. */
  private static Generated parse(byte[] body) {
    JsonNode tree;
    try {
      tree = JSON.readTree(body);
    } catch (JacksonException e) {
      throw new IllegalStateException("account number generator answered malformed JSON");
    }
    String number = text(tree, "account_number");
    String bank = text(tree, "bank_name");
    if (number.isBlank() || bank.isBlank()) {
      throw new IllegalStateException(
          "account number generator answered without account_number or bank_name");
    }
    return new Generated(number, bank);
  }

  private static String text(JsonNode tree, String field) {
    JsonNode node = tree.get(field);
    return node != null && node.isString() ? node.asString().strip() : "";
  }
}
