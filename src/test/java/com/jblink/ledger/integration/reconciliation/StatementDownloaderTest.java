package com.jblink.ledger.integration.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.integration.net.AddressPolicy;
import com.jblink.ledger.integration.net.HostResolver;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Streamed URL fetch (08 §5.1, 07 §10, 10 §4 security): redirects are re-checked hop by hop, the
 * body is capped and the whole fetch is bounded by the timeout. The statement server is on
 * loopback, so loopback is allowed here; {@code internal.test} resolves to a private address.
 */
class StatementDownloaderTest {

  static HttpServer server;
  static final java.util.concurrent.atomic.AtomicReference<String> lastHost =
      new java.util.concurrent.atomic.AtomicReference<>();

  static final HostResolver DNS =
      host ->
          switch (host) {
            case "localhost", "statements.test" ->
                new InetAddress[] {InetAddress.getByName("127.0.0.1")};
            case "internal.test" -> new InetAddress[] {InetAddress.getByName("10.0.0.5")};
            default -> throw new UnknownHostException(host);
          };

  static final AddressPolicy LOOPBACK_OR_PUBLIC =
      a -> a.isLoopbackAddress() || AddressPolicy.PUBLIC_ONLY.allows(a);

  @BeforeAll
  static void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/data.csv", e -> reply(e, 200, "amount\n1\n"));
    server.createContext(
        "/host",
        e -> {
          lastHost.set(e.getRequestHeaders().getFirst("Host"));
          reply(e, 200, "ok");
        });
    server.createContext(
        "/chunked",
        e -> {
          e.sendResponseHeaders(200, 0);
          try (OutputStream out = e.getResponseBody()) {
            out.write("amount\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.write("1\n".getBytes(StandardCharsets.UTF_8));
          }
        });
    server.createContext("/big", e -> reply(e, 200, "x".repeat(10_000)));
    server.createContext("/error", e -> reply(e, 503, "down"));
    server.createContext("/to-internal", e -> redirect(e, "http://internal.test/data.csv"));
    server.createContext("/to-data", e -> redirect(e, "data.csv"));
    server.createContext("/loop", e -> redirect(e, "/loop"));
    server.createContext(
        "/slow-body",
        e -> {
          e.sendResponseHeaders(200, 0);
          try (OutputStream out = e.getResponseBody()) {
            for (int i = 0; i < 40; i++) {
              out.write('a');
              out.flush();
              Thread.sleep(100);
            }
          } catch (InterruptedException | IOException ignored) {
            // the client gave up
          }
        });
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.start();
  }

  @AfterAll
  static void stop() {
    server.stop(0);
  }

  StatementDownloader downloader(List<String> whitelist, Duration timeout, long maxBytes) {
    return new StatementDownloader(
        new UploadUrlGuard(whitelist, DNS, LOOPBACK_OR_PUBLIC), timeout, maxBytes);
  }

  @Test
  void aWhitelistedUrlIsStreamedToATemporaryFileThatIsDeletedOnClose() throws IOException {
    Path file;
    try (StatementDownloader.Download d =
        downloader(List.of("localhost"), Duration.ofSeconds(5), 1_000).download(url("/data.csv"))) {
      file = d.file();
      assertThat(d.filename()).isEqualTo("data.csv");
      assertThat(Files.readString(file)).isEqualTo("amount\n1\n");
    }
    assertThat(file).doesNotExist();
  }

  // DNS rebinding: the connection goes to the address the guard approved. statements.test exists
  // only in the guard's resolver, so a client that resolved the name again could not connect.
  @Test
  void theConnectionIsPinnedToTheApprovedAddressAndKeepsTheHostHeader() throws IOException {
    String url = "http://statements.test:" + server.getAddress().getPort() + "/host";
    try (StatementDownloader.Download d =
        downloader(List.of("statements.test"), Duration.ofSeconds(5), 1_000).download(url)) {
      assertThat(Files.readString(d.file())).isEqualTo("ok");
    }
    assertThat(lastHost.get()).isEqualTo("statements.test:" + server.getAddress().getPort());
  }

  @Test
  void aChunkedBodyIsReadInFull() throws IOException {
    try (StatementDownloader.Download d =
        downloader(List.of("localhost"), Duration.ofSeconds(5), 1_000).download(url("/chunked"))) {
      assertThat(Files.readString(d.file())).isEqualTo("amount\n1\n");
    }
  }

  @Test
  void aRedirectWithinTheWhitelistIsFollowed() throws IOException {
    try (StatementDownloader.Download d =
        downloader(List.of("localhost"), Duration.ofSeconds(5), 1_000).download(url("/to-data"))) {
      assertThat(Files.readString(d.file())).isEqualTo("amount\n1\n");
    }
  }

  @Test
  void aWhitelistedHostRedirectingToAPrivateAddressIsRefused() {
    assertCode(
        () ->
            downloader(List.of("localhost", "internal.test"), Duration.ofSeconds(5), 1_000)
                .download(url("/to-internal")),
        ErrorCode.RECON_UPLOAD_HOST_NOT_ALLOWED);
  }

  @Test
  void tooManyRedirectsFail() {
    assertCode(
        () -> downloader(List.of("localhost"), Duration.ofSeconds(5), 1_000).download(url("/loop")),
        ErrorCode.RECON_UPLOAD_PROCESSING_FAILED);
  }

  @Test
  void aNon2xxAnswerFails() {
    assertCode(
        () ->
            downloader(List.of("localhost"), Duration.ofSeconds(5), 1_000).download(url("/error")),
        ErrorCode.RECON_UPLOAD_PROCESSING_FAILED);
  }

  @Test
  void aBodyOverTheLimitIsPayloadTooLarge() {
    assertCode(
        () -> downloader(List.of("localhost"), Duration.ofSeconds(5), 1_000).download(url("/big")),
        ErrorCode.GEN_PAYLOAD_TOO_LARGE);
  }

  @Test
  void aSlowBodyIsCutOffAtTheTimeout() {
    long start = System.nanoTime();
    assertCode(
        () ->
            downloader(List.of("localhost"), Duration.ofMillis(800), 1_000)
                .download(url("/slow-body")),
        ErrorCode.RECON_UPLOAD_PROCESSING_FAILED);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
  }

  private static void assertCode(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private static String url(String path) {
    return "http://localhost:" + server.getAddress().getPort() + path;
  }

  private static void redirect(HttpExchange e, String location) throws IOException {
    e.getResponseHeaders().add("Location", location);
    e.sendResponseHeaders(302, -1);
    e.close();
  }

  private static void reply(HttpExchange e, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    e.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = e.getResponseBody()) {
      out.write(bytes);
    }
  }
}
