package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.response.ExtractableResponse;
import io.restassured.response.Response;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;

/**
 * Ticket 12: distributed Bucket4j rate limits over two application instances sharing one Redis (07
 * §3, §6; 09 §1). The bucket is the authenticated caller's ({@code
 * ledger:ratelimit:principal:<spiffe id>}, ADR 0005). The global limit is a burst of {@value
 * #BURST} with a refill so slow that no token comes back during a test. Ports Jblink {@code
 * TestRateLimitMiddleware}.
 *
 * <p>Only this class configures a limit, so the shared test callers' buckets matter nowhere else;
 * each test starts with them emptied.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.rate-limit.burst=" + RateLimitIT.BURST,
      "ledger.rate-limit.rps=" + RateLimitIT.RPS
    })
@Import(LedgerContainersConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RateLimitIT {

  static final int BURST = 4;
  static final String RPS = "0.01";

  /** A cheap authenticated read that every caller with the reader role may make. */
  private static final String PROBE = "/ledgers?limit=1";

  @LocalServerPort int port;
  @Autowired RedissonClient redis;

  ConfigurableApplicationContext second;
  int secondPort;

  @BeforeAll
  void startASecondInstance() {
    String[] args = {
      "--server.port=0",
      "--spring.datasource.url=" + LedgerContainers.jdbcUrl(),
      "--spring.datasource.username=" + LedgerContainers.APP_USER,
      "--spring.datasource.password=" + LedgerContainers.APP_PASSWORD,
      "--spring.datasource.hikari.minimum-idle=1",
      "--spring.datasource.hikari.maximum-pool-size=4",
      "--spring.data.redis.url=" + LedgerContainers.redisUrl(),
      "--ledger.rate-limit.burst=" + BURST,
      "--ledger.rate-limit.rps=" + RPS
    };
    second = SpringApplication.run(LedgerApplication.class, args);
    secondPort = Integer.parseInt(second.getEnvironment().getProperty("local.server.port", "0"));
  }

  @AfterAll
  void stopTheSecondInstance() {
    if (second != null) {
      second.close();
    }
    emptyTheBuckets();
  }

  @BeforeEach
  void emptyTheBuckets() {
    redis.getKeys().deleteByPattern(RedisKeys.rateLimitPrincipal("*"));
    redis.getKeys().deleteByPattern(RedisKeys.rateLimitIp("*"));
  }

  @Test
  void aCallersBurstIsSharedByBothInstancesThen429WithRetryAfter() {
    for (int i = 0; i < BURST; i++) {
      assertThat(probe(i % 2 == 0 ? port : secondPort, TestCallers.READER).statusCode())
          .isEqualTo(200);
    }
    for (int instance : List.of(port, secondPort)) {
      ExtractableResponse<Response> limited = probe(instance, TestCallers.READER);
      assertThat(limited.statusCode()).isEqualTo(429);
      assertThat(limited.contentType()).startsWith("application/json");
      assertThat(limited.<String>path("error_detail.code")).isEqualTo("GEN_RATE_LIMITED");
      assertThat(limited.<String>path("error")).isEqualTo(limited.path("error_detail.message"));
      assertThat(Long.parseLong(limited.header("Retry-After"))).isPositive();
    }
  }

  @Test
  void oneCallerNeverConsumesAnothersCapacity() {
    for (int i = 0; i < BURST; i++) {
      probe(i % 2 == 0 ? port : secondPort, TestCallers.READER);
    }
    assertThat(probe(port, TestCallers.READER).statusCode()).isEqualTo(429);
    assertThat(probe(secondPort, TestCallers.READER).statusCode()).isEqualTo(429);

    // Another certificate identity has its own bucket, on either instance.
    assertThat(probe(port, TestCallers.ALL).statusCode()).isEqualTo(200);
    assertThat(probe(secondPort, TestCallers.ALL).statusCode()).isEqualTo(200);
  }

  @Test
  void requestsWithoutAnIdentityAreRefusedBeforeAnyBucketAndHealthProbesAreNeverLimited() {
    // Authentication runs first: an anonymous or unknown caller is refused, never limited, and
    // consumes nothing (an anonymous bucket exists only with ledger.security.secure=false).
    for (int i = 0; i < BURST + 2; i++) {
      int instance = i % 2 == 0 ? port : secondPort;
      assertThat(given().port(instance).get(PROBE).statusCode()).isEqualTo(401);
      assertThat(probe(instance, TestCallers.UNKNOWN).statusCode()).isEqualTo(403);
    }
    assertThat(
            redis
                .getKeys()
                .countExists(
                    RedisKeys.rateLimitIp("127.0.0.1"),
                    RedisKeys.rateLimitIp("0:0:0:0:0:0:0:1"),
                    RedisKeys.rateLimitPrincipal(TestCallers.UNKNOWN)))
        .isZero();

    for (int i = 0; i < BURST + 2; i++) {
      for (String path : List.of("/", "/health", "/actuator/health/liveness")) {
        given().port(i % 2 == 0 ? port : secondPort).get(path).then().statusCode(200);
      }
    }
  }

  @Test
  void bucketsAreStoredUnderTheCallersRedisKey() {
    assertThat(probe(port, TestCallers.READER).statusCode()).isEqualTo(200);

    String key = "ledger:ratelimit:principal:" + TestCallers.READER;
    assertThat(RedisKeys.rateLimitPrincipal(TestCallers.READER)).isEqualTo(key);
    assertThat(redis.getKeys().countExists(key)).isEqualTo(1);
    assertThat(redis.getKeys().remainTimeToLive(key)).isPositive();
  }

  private static ExtractableResponse<Response> probe(int instance, String caller) {
    return TestCallers.as(instance, caller).get(PROBE).then().extract();
  }
}
