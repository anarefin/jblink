package com.jblink.ledger.queue.producer;

import java.math.BigInteger;
import java.util.Map;

/**
 * {@code used_memory} and {@code maxmemory} from Redis {@code INFO memory} (port of Jblink {@code
 * parseRedisMemoryInfo}). Unparseable values read as 0; a {@code maxmemory} of 0 means Redis has no
 * memory limit, which never reaches a percentage.
 */
public record RedisMemoryInfo(long usedBytes, long maxBytes) {

  /** Parses the raw {@code INFO memory} text ({@code key:value} lines, {@code #} comments). */
  public static RedisMemoryInfo parse(String info) {
    long used = 0;
    long max = 0;
    for (String raw : info.split("\n", -1)) {
      String line = raw.strip();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      int colon = line.indexOf(':');
      if (colon < 0) {
        continue;
      }
      String key = line.substring(0, colon);
      String value = line.substring(colon + 1);
      if (key.equals("used_memory")) {
        used = parseLong(value);
      } else if (key.equals("maxmemory")) {
        max = parseLong(value);
      }
    }
    return new RedisMemoryInfo(used, max);
  }

  /** From an {@code INFO memory} reply already split into fields (Redisson's form). */
  public static RedisMemoryInfo of(Map<String, String> fields) {
    return new RedisMemoryInfo(
        parseLong(fields.getOrDefault("used_memory", "")),
        parseLong(fields.getOrDefault("maxmemory", "")));
  }

  /** {@code used / max >= percent / 100}, in exact integer arithmetic; false without a limit. */
  public boolean reaches(int percent) {
    if (maxBytes <= 0) {
      return false;
    }
    return BigInteger.valueOf(usedBytes)
            .multiply(BigInteger.valueOf(100))
            .compareTo(BigInteger.valueOf(percent).multiply(BigInteger.valueOf(maxBytes)))
        >= 0;
  }

  /** A higher {@code used / max} than {@code other}; a node without a limit is never fuller. */
  public boolean fullerThan(RedisMemoryInfo other) {
    if (maxBytes <= 0) {
      return false;
    }
    if (other.maxBytes <= 0) {
      return true;
    }
    return BigInteger.valueOf(usedBytes)
            .multiply(BigInteger.valueOf(other.maxBytes))
            .compareTo(BigInteger.valueOf(other.usedBytes).multiply(BigInteger.valueOf(maxBytes)))
        > 0;
  }

  private static long parseLong(String s) {
    try {
      return Long.parseLong(s.strip());
    } catch (NumberFormatException e) {
      return 0;
    }
  }
}
