package com.jblink.ledger.testsupport;

import java.time.Duration;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * A singleton {@code typesense/typesense:30.2} container (the compose {@code search} profile's
 * image) for search tests (ticket 33). Started on first use; each test should use its own tenants,
 * since collections are shared.
 */
public final class TypesenseTestContainer {

  public static final String API_KEY = "typesense-test-admin-key";

  private static final GenericContainer<?> TYPESENSE =
      new GenericContainer<>("typesense/typesense:30.2")
          .withCommand("--data-dir", "/tmp", "--api-key", API_KEY, "--enable-cors")
          .withExposedPorts(8108)
          .waitingFor(
              Wait.forHttp("/health").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(2)));

  private TypesenseTestContainer() {}

  /** The base URL, starting the container if needed. */
  public static synchronized String url() {
    if (!TYPESENSE.isRunning()) {
      TYPESENSE.start();
    }
    return "http://%s:%d".formatted(TYPESENSE.getHost(), TYPESENSE.getMappedPort(8108));
  }
}
