package com.jblink.ledger.integration.net;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.integration.net.OutboundUrlGuard.Target;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link PinnedHttpClient} against raw sockets: one deadline bounds connect, head and body, and the
 * response head is capped (interim responses, total bytes).
 */
class PinnedHttpClientTest {

  interface Script {
    void play(OutputStream out) throws IOException, InterruptedException;
  }

  final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
  ServerSocket server;

  final PinnedHttpClient client = PinnedHttpClient.withDefaultTls(Duration.ofSeconds(5));

  @AfterEach
  void stop() throws IOException {
    if (server != null) {
      server.close();
    }
    pool.shutdownNow();
  }

  @Test
  void aNormalResponseIsRead() throws IOException {
    serve(out -> out.write(ascii("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok")));
    try (PinnedHttpClient.Response r =
        client.get(target(), Map.of(), deadlineIn(Duration.ofSeconds(5)))) {
      assertThat(r.status()).isEqualTo(200);
      assertThat(new String(r.body().readAllBytes(), StandardCharsets.US_ASCII)).isEqualTo("ok");
    }
  }

  @Test
  void aFewInterimResponsesAreSkipped() throws IOException {
    serve(out ->
        out.write(
            ascii(
                "HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 102 Processing\r\n\r\n"
                    + "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")));
    try (PinnedHttpClient.Response r =
        client.get(target(), Map.of(), deadlineIn(Duration.ofSeconds(5)))) {
      assertThat(r.status()).isEqualTo(200);
    }
  }

  @Test
  void endlessInterimResponsesAreRefused() {
    serve(out -> {
      for (int i = 0; i < 1_000; i++) {
        out.write(ascii("HTTP/1.1 100 Continue\r\n\r\n"));
      }
    });
    assertThatThrownBy(() -> client.get(target(), Map.of(), deadlineIn(Duration.ofSeconds(5))))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("interim");
  }

  @Test
  void aHeadOverTheByteCapIsRefused() {
    serve(out -> {
      out.write(ascii("HTTP/1.1 200 OK\r\n"));
      for (int i = 0; i < 90; i++) {
        out.write(ascii("X-Pad-" + i + ": " + "p".repeat(200) + "\r\n"));
      }
      out.write(ascii("\r\n"));
    });
    assertThatThrownBy(() -> client.get(target(), Map.of(), deadlineIn(Duration.ofSeconds(5))))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("head");
  }

  @Test
  void aTricklingHeadIsCutOffAtTheDeadline() {
    serve(out -> {
      out.write(ascii("HTTP/1.1 200 OK\r\nX-Slow: "));
      for (int i = 0; i < 100; i++) {
        out.write('a');
        out.flush();
        Thread.sleep(50);
      }
    });
    long start = System.nanoTime();
    assertThatThrownBy(() -> client.get(target(), Map.of(), deadlineIn(Duration.ofMillis(600))))
        .isInstanceOf(IOException.class);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(2_000));
  }

  @Test
  void aTricklingBodyIsCutOffAtTheDeadline() throws IOException {
    serve(out -> {
      out.write(ascii("HTTP/1.1 200 OK\r\n\r\n"));
      for (int i = 0; i < 100; i++) {
        out.write('b');
        out.flush();
        Thread.sleep(50);
      }
    });
    long start = System.nanoTime();
    try (PinnedHttpClient.Response r =
        client.get(target(), Map.of(), deadlineIn(Duration.ofMillis(600)))) {
      InputStream body = r.body();
      assertThatThrownBy(body::readAllBytes).isInstanceOf(IOException.class);
    }
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(2_000));
  }

  @Test
  void aPassedDeadlineFailsBeforeConnecting() {
    serve(out -> out.write(ascii("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")));
    assertThatThrownBy(() -> client.get(target(), Map.of(), System.nanoTime() - 1))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("deadline");
  }

  private void serve(Script script) {
    try {
      server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    pool.submit(() -> {
      try (Socket s = server.accept();
          OutputStream out = s.getOutputStream()) {
        drainRequestHead(s.getInputStream());
        script.play(out);
        out.flush();
      } catch (IOException | InterruptedException ignored) {
        // the client gave up
      }
      return null;
    });
  }

  private static void drainRequestHead(InputStream in) throws IOException {
    int state = 0;
    int c;
    while (state < 4 && (c = in.read()) >= 0) {
      state = (c == '\r' && state % 2 == 0) || (c == '\n' && state % 2 == 1) ? state + 1 : 0;
    }
  }

  private Target target() {
    int port = server.getLocalPort();
    return new Target(
        URI.create("http://statements.test:" + port + "/x"),
        "statements.test",
        port,
        List.of(InetAddress.getLoopbackAddress()));
  }

  private static long deadlineIn(Duration d) {
    return System.nanoTime() + d.toNanos();
  }

  private static byte[] ascii(String s) {
    return s.getBytes(StandardCharsets.US_ASCII);
  }
}
