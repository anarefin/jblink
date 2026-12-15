package com.jblink.ledger.testsupport;

import java.time.Duration;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * A singleton MinIO container, the compose file's image (pinned by digest), for S3 tests (ticket
 * 39). Started on first use; each test should use its own bucket or keys.
 */
public final class MinioTestContainer {

  public static final String ACCESS_KEY = "minio-test-user";
  public static final String SECRET_KEY = "minio-test-secret-key";
  public static final String REGION = "us-east-1";

  private static final GenericContainer<?> MINIO =
      new GenericContainer<>(
              "cgr.dev/chainguard/minio:latest@sha256:"
                  + "b288eaa709ba2f799a39e9a8ceda71a08fabf90109b12c90badba9afff29485c")
          .withCommand("server", "/data")
          .withEnv("MINIO_ROOT_USER", ACCESS_KEY)
          .withEnv("MINIO_ROOT_PASSWORD", SECRET_KEY)
          .withExposedPorts(9000)
          .waitingFor(
              Wait.forHttp("/minio/health/live")
                  .forStatusCode(200)
                  .withStartupTimeout(Duration.ofMinutes(2)));

  private MinioTestContainer() {}

  /** The S3 endpoint, starting the container if needed. */
  public static synchronized String endpoint() {
    if (!MINIO.isRunning()) {
      MINIO.start();
    }
    return "http://%s:%d".formatted(MINIO.getHost(), MINIO.getMappedPort(9000));
  }
}
