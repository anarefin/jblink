package com.jblink.ledger.common.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ID-1: public ids are {@code <prefix>_<uuidv7>}. */
class UuidV7IdGeneratorTest {

  @Test
  void idsArePrefixedVersion7UuidsCarryingTheMillisecondTimestamp() {
    Instant now = Instant.parse("2026-11-28T10:15:30.123Z");
    IdGenerator ids = new UuidV7IdGenerator(Clock.fixed(now, ZoneOffset.UTC), new SecureRandom());

    String id = ids.next("tnt");

    assertThat(id)
        .matches("tnt_[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    UUID uuid = UUID.fromString(id.substring(4));
    assertThat(uuid.version()).isEqualTo(7);
    assertThat(uuid.variant()).isEqualTo(2);
    assertThat(uuid.getMostSignificantBits() >>> 16).isEqualTo(now.toEpochMilli());
  }

  @Test
  void idsFromLaterMillisecondsSortAfterEarlierOnes() {
    Instant t0 = Instant.parse("2026-11-28T10:15:30.123Z");
    String earlier =
        new UuidV7IdGenerator(Clock.fixed(t0, ZoneOffset.UTC), new SecureRandom()).next("ldg");
    String later =
        new UuidV7IdGenerator(Clock.fixed(t0.plusMillis(1), ZoneOffset.UTC), new SecureRandom())
            .next("ldg");

    assertThat(later).isGreaterThan(earlier);
  }

  @Test
  void consecutiveIdsAreDistinct() {
    IdGenerator ids = new UuidV7IdGenerator(Clock.systemUTC(), new SecureRandom());
    assertThat(ids.next("txn")).isNotEqualTo(ids.next("txn"));
  }
}
