package com.jblink.ledger.app.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 09 §1, ADR 0004: which Redis settings count as an address. */
class RedisRequirementTest {

  @Test
  void aUrlHostOrClusterIsAnAddress() {
    assertThat(new RedisRequirement("redis://r:6379", null, null, null).isAddressConfigured())
        .isTrue();
    assertThat(new RedisRequirement(null, "r", null, null).isAddressConfigured()).isTrue();
    assertThat(
            new RedisRequirement(null, null, new RedisRequirement.Cluster(List.of("r1:6379")), null)
                .isAddressConfigured())
        .isTrue();
  }

  @Test
  void aSentinelMasterWithNodesIsAnAddress() {
    RedisRequirement sentinel =
        new RedisRequirement(
            null,
            null,
            null,
            new RedisRequirement.Sentinel("jblink-redis", List.of("s1:26379", "s2:26379")));

    assertThat(sentinel.isAddressConfigured()).isTrue();
  }

  @Test
  void anIncompleteSentinelIsNotAnAddress() {
    assertThat(
            new RedisRequirement(
                    null, null, null, new RedisRequirement.Sentinel("jblink-redis", List.of()))
                .isAddressConfigured())
        .isFalse();
    assertThat(
            new RedisRequirement(
                    null, null, null, new RedisRequirement.Sentinel(" ", List.of("s1:26379")))
                .isAddressConfigured())
        .isFalse();
  }

  @Test
  void nothingSetIsNotAnAddress() {
    assertThat(new RedisRequirement(null, " ", null, null).isAddressConfigured()).isFalse();
  }
}
