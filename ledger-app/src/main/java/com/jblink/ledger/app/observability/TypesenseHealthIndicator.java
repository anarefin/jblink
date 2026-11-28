package com.jblink.ledger.app.observability;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * Readiness of the search backend (09 §2): {@code GET <ledger.search.typesense.url>/health} must
 * answer 2xx. Registered only when search is enabled. Reports no URL, key or response body.
 */
public final class TypesenseHealthIndicator implements HealthIndicator {

  public static final String NAME = "typesense";

  private static final Duration TIMEOUT = Duration.ofSeconds(2);

  private final URI health;
  private final HttpClient client;

  public TypesenseHealthIndicator(String baseUrl) {
    this.health = URI.create(baseUrl.trim().replaceAll("/+$", "") + "/health");
    this.client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
  }

  @Override
  public Health health() {
    HttpRequest request = HttpRequest.newBuilder(health).timeout(TIMEOUT).GET().build();
    try {
      int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
      return status >= 200 && status < 300
          ? Health.up().build()
          : Health.down().withDetail("status", status).build();
    } catch (IOException e) {
      return Health.down().withDetail("error", e.getClass().getSimpleName()).build();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Health.down().withDetail("error", "interrupted").build();
    }
  }
}
