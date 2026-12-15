package com.jblink.ledger.common.util;

import java.time.Clock;
import java.util.Random;
import java.util.UUID;

/**
 * RFC 9562 version-7 UUIDs (ID-1): a 48-bit Unix millisecond timestamp followed by random bits, so
 * ids sort by creation time and index well.
 */
public final class UuidV7IdGenerator implements IdGenerator {

  private final Clock clock;
  private final Random random;

  public UuidV7IdGenerator(Clock clock, Random random) {
    this.clock = clock;
    this.random = random;
  }

  @Override
  public String next(String prefix) {
    return prefix + "_" + uuid();
  }

  @Override
  public UUID nextUuid() {
    return uuid();
  }

  UUID uuid() {
    long millis = clock.millis();
    long randA = random.nextInt(1 << 12);
    long msb = (millis << 16) | (0x7L << 12) | randA;
    long lsb = (random.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
    return new UUID(msb, lsb);
  }
}
