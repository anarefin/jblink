package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.CreatedTenant;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.jblink.ledger.testsupport.LocalJwtIssuer;
import io.restassured.response.ExtractableResponse;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Failed authentication is limited per client address before any credential is checked (07 §4.1,
 * §6): after {@value #LIMIT} refused credentials (bad API key, master key, platform key or bearer
 * token) the address gets 429 {@code GEN_RATE_LIMITED}. Two client addresses are the IPv4 and IPv6
 * loopbacks.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.rate-limit.auth-failures.limit=" + AuthFailureRateLimitIT.LIMIT,
      "ledger.rate-limit.auth-failures.period=1h",
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class AuthFailureRateLimitIT {

  static final int LIMIT = 5;
  static final LocalJwtIssuer IDP = LocalJwtIssuer.shared();

  @DynamicPropertySource
  static void jwt(DynamicPropertyRegistry registry) {
    registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", IDP::issuer);
    registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDP::jwkSetUri);
    registry.add(
        "spring.security.oauth2.resourceserver.jwt.audiences", () -> LocalJwtIssuer.AUDIENCE);
  }

  @LocalServerPort int port;
  @Autowired TenantService tenants;
  @Autowired RedissonClient redis;

  @BeforeEach
  void freshBuckets() {
    redis.getKeys().deleteByPattern("ledger:ratelimit:authfail:*");
  }

  @Test
  void repeatedBadCredentialsFromOneAddressGet429WhileAnotherAddressIsUnaffected() {
    assumeTrue(ipv6LoopbackReachable(), "needs the IPv6 loopback as a second client address");
    CreatedTenant t = tenant();
    String wrongMaster = "mk_" + t.tenant().tenantId() + "_wrong-secret";
    List<UnaryOperator<RequestSpecification>> badCredentials =
        List.of(
            r -> r.header("X-Jblink-Key", "not-a-real-api-key-" + UUID.randomUUID()),
            r -> r.header("X-Jblink-Key", wrongMaster),
            r -> r.header("X-Platform-Key", "wrong-platform-key"),
            r -> r.header("Authorization", "Bearer not.a.jwt"));

    for (int i = 0; i < LIMIT; i++) {
      assertThat(call(ipv4(), badCredentials.get(i % badCredentials.size())).statusCode())
          .isEqualTo(401);
    }
    for (UnaryOperator<RequestSpecification> bad : badCredentials) {
      ExtractableResponse<Response> limited = call(ipv4(), bad);
      assertThat(limited.statusCode()).isEqualTo(429);
      assertThat(limited.contentType()).startsWith("application/json");
      assertThat(limited.<String>path("error_detail.code")).isEqualTo("GEN_RATE_LIMITED");
      assertThat(limited.<String>path("error")).isEqualTo(limited.path("error_detail.message"));
      assertThat(Long.parseLong(limited.header("Retry-After"))).isPositive();
    }
    // The blocked address is refused before its credential is checked; probes stay open.
    assertThat(call(ipv4(), r -> r.header("X-Jblink-Key", t.masterKey())).statusCode())
        .isEqualTo(429);
    for (String path : List.of("/", "/health", "/actuator/health/liveness")) {
      assertThat(ipv4().get(path).statusCode()).isEqualTo(200);
    }

    assertThat(call(ipv6(), r -> r.header("X-Jblink-Key", t.masterKey())).statusCode())
        .isEqualTo(200);
    assertThat(call(ipv6(), badCredentials.get(0)).statusCode()).isEqualTo(401);
  }

  @Test
  void concurrentBadCredentialsCannotExceedTheLimit() throws Exception {
    int callers = LIMIT * 3;
    ExecutorService pool = Executors.newFixedThreadPool(callers);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Integer>> statuses = new ArrayList<>();
      for (int i = 0; i < callers; i++) {
        statuses.add(
            pool.submit(() -> {
              start.await();
              return call(ipv4(), r -> r.header("X-Jblink-Key", "bad-" + UUID.randomUUID()))
                  .statusCode();
            }));
      }
      start.countDown();
      List<Integer> results = new ArrayList<>();
      for (Future<Integer> status : statuses) {
        results.add(status.get(30, TimeUnit.SECONDS));
      }

      assertThat(results).filteredOn(s -> s == 401).hasSizeLessThanOrEqualTo(LIMIT);
      assertThat(results).filteredOn(s -> s == 429).hasSizeGreaterThanOrEqualTo(callers - LIMIT);
      assertThat(results).containsOnly(401, 429);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void successfulRequestsAreNotCountedAsFailures() {
    String master = tenant().masterKey();

    for (int i = 0; i < LIMIT * 3; i++) {
      assertThat(call(ipv4(), r -> r.header("X-Jblink-Key", master)).statusCode()).isEqualTo(200);
    }
    assertThat(call(ipv4(), r -> r.header("X-Jblink-Key", "bad-" + UUID.randomUUID())).statusCode())
        .isEqualTo(401);
  }

  private CreatedTenant tenant() {
    return tenants.create(
        new NewTenant("af-" + UUID.randomUUID(), null, null, null, Map.of(), Map.of()));
  }

  /**
   * One probe call. Item 20: a run once failed with a connection reset, a transport failure before
   * any HTTP answer (so before the limiter decided anything). Such a call is sent once more on a
   * new connection; every assertion is still on the HTTP statuses the server answered.
   */
  private static ExtractableResponse<Response> call(
      RequestSpecification client, UnaryOperator<RequestSpecification> credential) {
    try {
      return credential.apply(client).get("/test-probe/tenant").then().extract();
    } catch (Exception e) { // RestAssured rethrows I/O exceptions unchecked or sneakily
      if (!(rootCause(e) instanceof java.net.SocketException)) {
        throw e instanceof RuntimeException r ? r : new IllegalStateException(e);
      }
      return credential
          .apply(client.header("Connection", "close"))
          .get("/test-probe/tenant")
          .then()
          .extract();
    }
  }

  private static Throwable rootCause(Throwable e) {
    Throwable t = e;
    while (t.getCause() != null && t.getCause() != t) {
      t = t.getCause();
    }
    return t;
  }

  private RequestSpecification ipv4() {
    return given().baseUri("http://127.0.0.1").port(port);
  }

  private RequestSpecification ipv6() {
    return given().baseUri("http://[::1]").port(port);
  }

  private boolean ipv6LoopbackReachable() {
    try (Socket s = new Socket()) {
      s.connect(new InetSocketAddress("::1", port), 1000);
      return true;
    } catch (IOException e) {
      return false;
    }
  }
}
