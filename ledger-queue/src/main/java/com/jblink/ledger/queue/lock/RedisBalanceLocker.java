package com.jblink.ledger.queue.lock;

import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link BalanceLocker} as the upstream ledger's {@code lock_all} (04 §2; ADR 0007): the keys
 * sorted, distinct and non-empty, one random token for all of them, and each attempt one Lua script
 * that takes every key with {@code SET key token NX PX lease} in order. A key already held (or of
 * another type: {@code WRONGTYPE} from an old Redisson hash lock) makes the script give back the
 * keys it took in this attempt, in reverse, and fail; nothing is ever held partially between
 * attempts. Failed attempts back off for a random {@code [1 ms, min(5 ms·2^attempt, 100 ms)]},
 * never past the wait's deadline; a timeout returns {@code null}. Any other Redis error is thrown.
 *
 * <p>Release is a compare-and-delete of every key in one script, run uninterruptibly so a cancelled
 * request still releases; a key that is gone or owned by another token is counted in {@value
 * #RELEASE_LOST_METRIC} and left alone. The scripts touch several keys, so they need a standalone
 * or Sentinel Redis (ADR 0004), as the delayed queue does.
 */
public class RedisBalanceLocker implements BalanceLocker {

  static final String RELEASE_LOST_METRIC = "ledger.lock.release.lost.total";

  static final long BASE_BACKOFF_MS = 5;
  static final long MAX_BACKOFF_MS = 100;

  /**
   * KEYS: the sorted keys. ARGV: token, lease ms. Returns 0 when every key was taken, else the
   * 1-based index of the key found held (after giving back the keys taken before it). A key that
   * already holds this token (a resent script after a client timeout) counts as taken and its lease
   * is renewed, so a retry never mistakes its own lock for someone else's.
   */
  static final String ACQUIRE =
      """
      for i = 1, #KEYS do
        local r
        if redis.pcall('GET', KEYS[i]) == ARGV[1] then
          r = redis.call('PEXPIRE', KEYS[i], ARGV[2])
        else
          r = redis.pcall('SET', KEYS[i], ARGV[1], 'NX', 'PX', ARGV[2])
        end
        local failed = (type(r) == 'table' and r.err ~= nil)
        if failed or not r then
          for j = i - 1, 1, -1 do
            if redis.call('GET', KEYS[j]) == ARGV[1] then redis.call('DEL', KEYS[j]) end
          end
          if failed and not string.find(r.err, 'WRONGTYPE', 1, true) then
            return redis.error_reply(r.err)
          end
          return i
        end
      end
      return 0
      """;

  /**
   * KEYS: the held keys. ARGV: token. Deletes each key still holding the token; returns how many
   * were gone or held by someone else (a hash from an old Redisson lock included).
   */
  static final String RELEASE =
      """
      local lost = 0
      for i = 1, #KEYS do
        local v = redis.pcall('GET', KEYS[i])
        if type(v) ~= 'table' and v == ARGV[1] then
          redis.call('DEL', KEYS[i])
        else
          lost = lost + 1
        end
      end
      return lost
      """;

  private static final Logger log = LoggerFactory.getLogger(RedisBalanceLocker.class);

  private final RedissonClient redisson;
  private final MeterRegistry meters;

  public RedisBalanceLocker(RedissonClient redisson, MeterRegistry meters) {
    this.redisson = redisson;
    this.meters = meters;
  }

  /** {@code sorted(distinct(non-empty(keys)))}. */
  static List<String> normalise(List<String> keys) {
    return keys.stream().filter(k -> k != null && !k.isEmpty()).distinct().sorted().toList();
  }

  @Override
  public @Nullable Held tryAcquire(List<String> keys, Duration wait, Duration lease)
      throws InterruptedException {
    List<String> sorted = normalise(keys);
    if (sorted.isEmpty()) {
      return () -> {};
    }
    String token = UUID.randomUUID().toString();
    String leaseMs = Long.toString(Math.max(1, lease.toMillis()));
    List<Object> scriptKeys = List.copyOf(sorted);
    long deadline = System.nanoTime() + Math.max(0, wait.toNanos());
    for (int attempt = 0; ; attempt++) {
      if (Thread.interrupted()) {
        throw new InterruptedException("interrupted while acquiring balance locks");
      }
      Long held;
      try {
        held = eval(ACQUIRE, scriptKeys, token, leaseMs);
      } catch (RuntimeException e) {
        // The script may have run even though the reply was lost (a timeout): give back anything
        // this token took, so no key stays held for the whole lease by nobody.
        giveBack(scriptKeys, token);
        throw e;
      }
      if (held != null && held == 0) {
        return () -> release(scriptKeys, token);
      }
      long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
      if (remainingMs <= 0) {
        giveBack(scriptKeys, token);
        return null;
      }
      long cap = Math.min(BASE_BACKOFF_MS << Math.min(attempt, 10), MAX_BACKOFF_MS);
      long sleep = ThreadLocalRandom.current().nextLong(1, cap + 1);
      Thread.sleep(Math.min(sleep, remainingMs));
    }
  }

  /**
   * Gives back every key still holding {@code token}, uninterruptibly and without throwing: a key
   * this caller no longer owns (its lease expired, and perhaps another caller holds it now) is
   * counted; the database version check catches any race that caused.
   */
  private void release(List<Object> keys, String token) {
    long lost;
    try {
      lost = Objects.requireNonNullElse(eval(RELEASE, keys, token), 0L);
    } catch (RuntimeException e) {
      lost = keys.size();
      log.warn("releasing {} balance locks failed: {}", keys.size(), e.toString());
    }
    if (lost > 0) {
      LedgerMetrics.counter(meters, RELEASE_LOST_METRIC).increment((double) lost);
      log.warn("{} balance lock(s) were no longer held at release (lease expired?)", lost);
    }
  }

  /** Best-effort release of whatever {@code token} still holds, after a failed acquire; silent. */
  private void giveBack(List<Object> keys, String token) {
    try {
      eval(RELEASE, keys, token);
    } catch (RuntimeException e) {
      log.debug("giving back balance locks after a failed acquire failed: {}", e.toString());
    }
  }

  /**
   * Runs one of the fixed scripts above (never caller input) without honouring interrupts, so a
   * cancelled caller still releases; a Redis failure is thrown as Redisson's own exception.
   */
  private @Nullable Long eval(String script, List<Object> keys, Object... args) {
    try {
      return redisson
          .getScript(StringCodec.INSTANCE)
          .<Long>evalAsync(RScript.Mode.READ_WRITE, script, RScript.ReturnType.LONG, keys, args)
          .toCompletableFuture()
          .join();
    } catch (CompletionException e) {
      if (e.getCause() instanceof RuntimeException cause) {
        throw cause;
      }
      throw e;
    }
  }
}
