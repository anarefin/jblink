package com.jblink.ledger.integration.account;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.account-number-generation.*} (09 §1; Jblink {@code account_number_generation}, JSON
 * only, so there is no {@code JBLINK_*} variable). Checked at startup: when enabled, the URL must
 * be an absolute {@code http}/{@code https} URL and the timeout positive.
 *
 * @param enableAutoGeneration whether a missing number or bank name is fetched from the service
 */
@ConfigurationProperties("ledger.account-number-generation")
public record AccountNumberGenerationProperties(
    @DefaultValue("false") boolean enableAutoGeneration, @DefaultValue HttpService httpService) {

  /**
   * The generator: a {@code GET} to {@code url} with {@code headers} (for example {@code
   * Authorization}), answered with {@code {account_number, bank_name}}.
   *
   * @param timeout bounds the connect and the wait for the response
   */
  public record HttpService(
      @Nullable String url,
      @DefaultValue("10s") Duration timeout,
      @DefaultValue Map<String, String> headers) {

    public HttpService {
      headers = Map.copyOf(headers);
    }

    /** Never prints the headers: {@code Authorization} is a credential. */
    @Override
    public String toString() {
      return "HttpService[url="
          + url
          + ", timeout="
          + timeout
          + ", headers="
          + headers.keySet()
          + "]";
    }
  }

  public AccountNumberGenerationProperties {
    if (enableAutoGeneration) {
      if (!isHttpUrl(httpService.url())) {
        throw new IllegalArgumentException(
            "ledger.account-number-generation.http-service.url must be an absolute http(s) URL"
                + " when enable-auto-generation is true");
      }
      if (!httpService.timeout().isPositive()) {
        throw new IllegalArgumentException(
            "ledger.account-number-generation.http-service.timeout must be positive");
      }
    }
  }

  private static boolean isHttpUrl(@Nullable String url) {
    if (url == null || url.isBlank()) {
      return false;
    }
    try {
      URI uri = new URI(url.strip());
      String scheme = uri.getScheme();
      return uri.isAbsolute()
          && scheme != null
          && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
          && uri.getHost() != null
          && !uri.getHost().isEmpty();
    } catch (URISyntaxException e) {
      return false;
    }
  }
}
