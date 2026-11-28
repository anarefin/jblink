package com.jblink.ledger.integration.net;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;

/**
 * The one place JDK {@link HttpClient}s are built, for outbound calls to operator-configured
 * services (the account-number generator, Typesense): a connect timeout and redirects never
 * followed. Tenant-set URLs (webhooks, hooks, uploads) never use these: they go through {@link
 * OutboundUrlGuard} and {@link PinnedHttpClient} ({@link PinnedClientHttpRequestFactory}).
 */
public final class HttpClients {

  private HttpClients() {}

  /** A JDK client with {@code connectTimeout}; redirects are not followed. */
  public static HttpClient jdk(Duration connectTimeout) {
    return HttpClient.newBuilder()
        .connectTimeout(connectTimeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  /** A {@code RestClient} request factory over {@link #jdk} with a read timeout. */
  public static ClientHttpRequestFactory requestFactory(
      Duration connectTimeout, Duration readTimeout) {
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk(connectTimeout));
    factory.setReadTimeout(readTimeout);
    return factory;
  }
}
