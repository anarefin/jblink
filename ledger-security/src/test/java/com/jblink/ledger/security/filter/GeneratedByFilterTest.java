package com.jblink.ledger.security.filter;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class GeneratedByFilterTest {

  private static final String ID = "spiffe://jblink.local/gateway";

  private static String stamp(String body, boolean metadataUpdate) {
    return new String(
        GeneratedByFilter.stamp(body.getBytes(StandardCharsets.UTF_8), ID, metadataUpdate),
        StandardCharsets.UTF_8);
  }

  @Test
  void aCreateWithoutMetaDataGetsOneHoldingTheStamp() {
    assertThat(stamp("{\"name\":\"x\"}", false))
        .contains("\"meta_data\":{\"JBLINK_GENERATED_BY\":\"" + ID + "\"}");
  }

  @Test
  void aMetadataUpdateWithoutMetaDataIsLeftAsSent() {
    assertThat(stamp("{\"wrong_field\":\"value\"}", true)).isEqualTo("{\"wrong_field\":\"value\"}");
  }

  @Test
  void aMetadataUpdateWithMetaDataIsStamped() {
    assertThat(stamp("{\"meta_data\":{\"k\":\"v\"}}", true))
        .contains("\"k\":\"v\"")
        .contains("\"JBLINK_GENERATED_BY\":\"" + ID + "\"");
  }
}
