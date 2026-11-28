package com.jblink.ledger.integration.net;

import io.micrometer.common.KeyValue;
import java.net.URI;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.http.client.observation.DefaultClientRequestObservationConvention;

/**
 * The {@code RestClient} observation for tenant-set URLs (item 8, 09 §2): a webhook or hook URL may
 * carry a secret token in its path or query, so the span and metric record only its origin ({@code
 * http.url = scheme://host[:port]}) and {@code uri = none}.
 */
public final class OriginOnlyObservationConvention
    extends DefaultClientRequestObservationConvention {

  private static final KeyValue URI_NONE = KeyValue.of("uri", "none");

  @Override
  protected KeyValue uri(ClientRequestObservationContext context) {
    return URI_NONE;
  }

  @Override
  protected KeyValue requestUri(ClientRequestObservationContext context) {
    ClientHttpRequest request = context.getCarrier();
    if (request == null) {
      return KeyValue.of("http.url", "none");
    }
    return KeyValue.of("http.url", origin(request.getURI()));
  }

  static String origin(URI uri) {
    StringBuilder b = new StringBuilder();
    b.append(uri.getScheme()).append("://").append(uri.getHost());
    if (uri.getPort() != -1) {
      b.append(':').append(uri.getPort());
    }
    return b.toString();
  }
}
