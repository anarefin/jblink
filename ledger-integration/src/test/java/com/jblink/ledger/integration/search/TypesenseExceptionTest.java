package com.jblink.ledger.integration.search;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Port of Jblink {@code internal/search/errors_test.go} ({@code TestIsMemoryBackpressure}). */
class TypesenseExceptionTest {

  @Test
  void recognizesWrappedNativeResponse() {
    TypesenseException e =
        new TypesenseException(
            422, "{\"message\": \"Rejecting write: OUT_OF_MEMORY (memory used 91%)\"}");
    assertThat(e.isBackpressure()).isTrue();
  }

  @Test
  void isCaseInsensitive() {
    assertThat(new TypesenseException(400, "out_of_memory").isBackpressure()).isTrue();
  }

  @Test
  void aServiceUnavailableAnswerIsBackpressure() {
    assertThat(new TypesenseException(503, "Not Ready or Lagging").isBackpressure()).isTrue();
  }

  @Test
  void doesNotClassifyOtherFailures() {
    assertThat(new TypesenseException(400, "Field `x` must be a string.").isBackpressure())
        .isFalse();
    assertThat(new TypesenseException(500, "boom").isBackpressure()).isFalse();
  }

  @Test
  void anUnreachableServerIsATransportFailureNotBackpressure() {
    TypesenseException e = TypesenseException.transport(new java.net.ConnectException("refused"));
    assertThat(e.isTransport()).isTrue();
    assertThat(e.isBackpressure()).isFalse();
  }
}
