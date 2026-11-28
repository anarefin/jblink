package com.jblink.ledger.web.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.PayloadTooLargeException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/** Request bodies without a usable Content-Length (chunked) are cut off while being read. */
class RequestSizeLimitFilterTest {

  private static final int LIMIT = 1024;

  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  void aChunkedBodyOverTheLimitCannotBeFullyRead() {
    AtomicInteger read = new AtomicInteger(-1);
    MockFilterChain chain = new MockFilterChain(reader(read));

    assertThatThrownBy(() ->
            new RequestSizeLimitFilter(LIMIT, json)
                .doFilter(chunked("a".repeat(LIMIT * 4)), new MockHttpServletResponse(), chain))
        .isInstanceOfSatisfying(
            PayloadTooLargeException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.GEN_PAYLOAD_TOO_LARGE));
    assertThat(read.get()).isEqualTo(-1);
  }

  @Test
  void aChunkedBodyWithinTheLimitIsReadNormally() throws Exception {
    AtomicInteger read = new AtomicInteger(-1);

    new RequestSizeLimitFilter(LIMIT, json)
        .doFilter(
            chunked("a".repeat(LIMIT)),
            new MockHttpServletResponse(),
            new MockFilterChain(reader(read)));

    assertThat(read.get()).isEqualTo(LIMIT);
  }

  @Test
  void aNonPositiveLimitDisablesTheCap() throws Exception {
    AtomicInteger read = new AtomicInteger(-1);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/echo");
    request.setContent("a".repeat(100_000).getBytes());
    MockHttpServletResponse response = new MockHttpServletResponse();

    new RequestSizeLimitFilter(0, json)
        .doFilter(request, response, new MockFilterChain(reader(read)));

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(read.get()).isEqualTo(100_000);
  }

  private static MockHttpServletRequest chunked(String body) {
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/echo") {
          @Override
          public long getContentLengthLong() {
            return -1;
          }

          @Override
          public int getContentLength() {
            return -1;
          }
        };
    request.setContent(body.getBytes());
    return request;
  }

  private static HttpServlet reader(AtomicInteger read) {
    return new HttpServlet() {
      @Override
      protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        read.set(req.getInputStream().readAllBytes().length);
      }
    };
  }
}
