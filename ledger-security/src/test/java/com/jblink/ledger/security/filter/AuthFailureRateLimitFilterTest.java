package com.jblink.ledger.security.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.security.service.RateLimit;
import com.jblink.ledger.security.service.RequestRateLimiter;
import jakarta.servlet.FilterChain;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * The pre-authentication limit on refused credentials per client address (07 §4.1, §6), against an
 * in-memory bucket that is atomic like the Redis one and never refills within a test.
 */
class AuthFailureRateLimitFilterTest {

  static final int LIMIT = 5;
  static final String ADDRESS = "203.0.113.7";

  final InMemoryLimiter limiter = new InMemoryLimiter();
  final AuthFailureRateLimitFilter filter =
      new AuthFailureRateLimitFilter(
          limiter, new RateLimit(1.0 / 3600, LIMIT), JsonMapper.builder().build());

  @Test
  void concurrentBadCredentialsBeyondTheLimitAreRefusedBeforeTheCredentialCheck() throws Exception {
    int callers = LIMIT * 3;
    AtomicInteger reachedCredentialCheck = new AtomicInteger();
    CountDownLatch settled = new CountDownLatch(callers);
    CountDownLatch release = new CountDownLatch(1);
    // Every caller that reaches the credential check is held there until all callers have either
    // reached it or been refused, so no 401 is recorded before the others are admitted.
    FilterChain refusingCredentialCheck =
        (req, res) -> {
          reachedCredentialCheck.incrementAndGet();
          settled.countDown();
          try {
            release.await(10, TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          ((MockHttpServletResponse) res).setStatus(401);
        };

    ExecutorService pool = Executors.newFixedThreadPool(callers);
    try {
      List<Future<Integer>> statuses = new ArrayList<>();
      for (int i = 0; i < callers; i++) {
        statuses.add(
            pool.submit(() -> {
              MockHttpServletResponse response = new MockHttpServletResponse();
              filter.doFilter(request(ADDRESS), response, refusingCredentialCheck);
              if (response.getStatus() == 429) {
                settled.countDown();
              }
              return response.getStatus();
            }));
      }
      settled.await(10, TimeUnit.SECONDS);
      release.countDown();
      List<Integer> results = new ArrayList<>();
      for (Future<Integer> status : statuses) {
        results.add(status.get(10, TimeUnit.SECONDS));
      }

      assertThat(reachedCredentialCheck.get()).isEqualTo(LIMIT);
      assertThat(results).filteredOn(s -> s == 401).hasSize(LIMIT);
      assertThat(results).filteredOn(s -> s == 429).hasSize(callers - LIMIT);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void requestsNotAnswered401GiveTheirTokenBack() throws Exception {
    for (int i = 0; i < LIMIT * 3; i++) {
      MockHttpServletResponse ok = new MockHttpServletResponse();
      filter.doFilter(request(ADDRESS), ok, (req, res) -> {});
      assertThat(ok.getStatus()).isEqualTo(200);
    }
    for (int i = 0; i < LIMIT; i++) {
      MockHttpServletResponse refused = new MockHttpServletResponse();
      filter.doFilter(
          request(ADDRESS), refused, (req, res) -> ((MockHttpServletResponse) res).setStatus(401));
      assertThat(refused.getStatus()).isEqualTo(401);
    }
    MockHttpServletResponse limited = new MockHttpServletResponse();
    filter.doFilter(request(ADDRESS), limited, (req, res) -> {});
    assertThat(limited.getStatus()).isEqualTo(429);
    assertThat(limited.getHeader("Retry-After")).isEqualTo("3600");
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
    "203.0.113.7, 203.0.113.7",
    "2001:db8:1:2:aaaa:bbbb:cccc:dddd, 2001:db8:1:2::/64",
    "2001:0DB8:0001:0002::1, 2001:db8:1:2::/64",
    "2001:db8::5, 2001:db8::/64",
    "2001:0:0:1:ffff::, 2001:0:0:1::/64",
    "0:0:0:0:0:0:0:1, ::/64",
    "::1, ::/64",
    "fe80::1%2, fe80::/64",
    "::ffff:1.2.3.4, 1.2.3.4",
    "0:0:0:0:0:ffff:102:304, 1.2.3.4",
    "unknown, unknown"
  })
  void bucketKeyIsTheIpv4AddressOrTheNormalisedIpv6Slash64(String remoteAddr, String keyed) {
    assertThat(AuthFailureRateLimitFilter.bucketKey(remoteAddr))
        .isEqualTo("ledger:ratelimit:authfail:" + keyed);
  }

  @Test
  void addressesInOneIpv6Slash64ShareABucket() throws Exception {
    for (int i = 0; i < LIMIT; i++) {
      MockHttpServletResponse refused = new MockHttpServletResponse();
      filter.doFilter(
          request("2001:db8:1:2::" + Integer.toHexString(i + 1)),
          refused,
          (req, res) -> ((MockHttpServletResponse) res).setStatus(401));
      assertThat(refused.getStatus()).isEqualTo(401);
    }
    MockHttpServletResponse rotated = new MockHttpServletResponse();
    filter.doFilter(request("2001:db8:1:2:dead:beef:0:1"), rotated, (req, res) -> {});
    assertThat(rotated.getStatus()).isEqualTo(429);

    MockHttpServletResponse otherPrefix = new MockHttpServletResponse();
    filter.doFilter(request("2001:db8:1:3::1"), otherPrefix, (req, res) -> {});
    assertThat(otherPrefix.getStatus()).isEqualTo(200);
  }

  // Jledger 19 (D-119.1): in gateway mode every request comes from the gateway's few addresses, so
  // concurrent accepted requests must never use the bucket up; only refusals are charged.
  @Test
  void chargingOnlyRefusalsNeverLimitsConcurrentAcceptedRequests() throws Exception {
    AuthFailureRateLimitFilter charging =
        new AuthFailureRateLimitFilter(
            limiter,
            new RateLimit(1.0 / 3600, LIMIT),
            JsonMapper.builder().build(),
            AuthFailureRateLimitFilter.Mode.CHARGE_REFUSALS);
    int callers = LIMIT * 10;
    CountDownLatch inFlight = new CountDownLatch(callers);
    FilterChain slowAccepted =
        (req, res) -> {
          inFlight.countDown();
          try {
            inFlight.await(10, TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        };
    ExecutorService pool = Executors.newFixedThreadPool(callers);
    try {
      List<Future<Integer>> statuses = new ArrayList<>();
      for (int i = 0; i < callers; i++) {
        statuses.add(
            pool.submit(() -> {
              MockHttpServletResponse response = new MockHttpServletResponse();
              charging.doFilter(request(ADDRESS), response, slowAccepted);
              return response.getStatus();
            }));
      }
      for (Future<Integer> status : statuses) {
        assertThat(status.get(10, TimeUnit.SECONDS)).isEqualTo(200);
      }
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void chargingOnlyRefusalsStillLimitsRepeatedRefusals() throws Exception {
    AuthFailureRateLimitFilter charging =
        new AuthFailureRateLimitFilter(
            limiter,
            new RateLimit(1.0 / 3600, LIMIT),
            JsonMapper.builder().build(),
            AuthFailureRateLimitFilter.Mode.CHARGE_REFUSALS);
    // A refusal that is not about the gateway secret (e.g. a wrong platform key sent through the
    // gateway) is never charged: the gateway's own address must not be locked out.
    FilterChain refusingOther = (req, res) -> ((MockHttpServletResponse) res).setStatus(401);
    for (int i = 0; i < LIMIT * 3; i++) {
      MockHttpServletResponse response = new MockHttpServletResponse();
      charging.doFilter(request(ADDRESS), response, refusingOther);
      assertThat(response.getStatus()).isEqualTo(401);
    }
    FilterChain refusing =
        (req, res) -> {
          req.setAttribute(GatewayAuthenticationFilter.SECRET_REFUSED_ATTRIBUTE, true);
          ((MockHttpServletResponse) res).setStatus(401);
        };

    for (int i = 0; i < LIMIT; i++) {
      MockHttpServletResponse response = new MockHttpServletResponse();
      charging.doFilter(request(ADDRESS), response, refusing);
      assertThat(response.getStatus()).isEqualTo(401);
    }
    MockHttpServletResponse limited = new MockHttpServletResponse();
    int[] reached = {0};
    charging.doFilter(request(ADDRESS), limited, (req, res) -> reached[0]++);
    assertThat(limited.getStatus()).isEqualTo(429);
    assertThat(reached[0]).isZero();
  }

  static MockHttpServletRequest request(String remoteAddr) {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/test-probe/tenant");
    request.setRemoteAddr(remoteAddr);
    return request;
  }

  /** {@code burst} tokens per key, taken atomically, never refilled. */
  static final class InMemoryLimiter implements RequestRateLimiter {

    private final Map<String, Long> taken = new HashMap<>();

    @Override
    public synchronized Optional<Duration> tryAcquire(String key, RateLimit limit) {
      long used = taken.getOrDefault(key, 0L);
      if (used >= limit.burst()) {
        return Optional.of(Duration.ofHours(1));
      }
      taken.put(key, used + 1);
      return Optional.empty();
    }

    @Override
    public synchronized Optional<Duration> peek(String key, RateLimit limit) {
      return taken.getOrDefault(key, 0L) >= limit.burst()
          ? Optional.of(Duration.ofHours(1))
          : Optional.empty();
    }

    @Override
    public synchronized void refund(String key, RateLimit limit) {
      taken.computeIfPresent(key, (k, used) -> used > 0 ? used - 1 : null);
    }
  }
}
