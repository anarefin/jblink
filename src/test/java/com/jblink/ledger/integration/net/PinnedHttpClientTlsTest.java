package com.jblink.ledger.integration.net;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.integration.net.OutboundUrlGuard.Target;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Item 9: the HTTPS path of {@link PinnedHttpClient}. The connection goes to the pinned address
 * (loopback here) while TLS sends the URL's host as SNI and checks the certificate against that
 * host, so pinning never weakens certificate checking.
 */
class PinnedHttpClientTlsTest {

  static final String HOST = "hooks.test";
  static final char[] PASSWORD = "changeit".toCharArray();

  @TempDir static Path dir;
  static SSLContext serverTls;
  static SSLSocketFactory trustingClient;

  final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
  SSLServerSocket server;

  /** A self-signed certificate for {@value #HOST}, made with the JDK's keytool. */
  @BeforeAll
  static void certificate() throws Exception {
    Path keystore = dir.resolve("server.p12");
    Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
    Process p =
        new ProcessBuilder(
                keytool.toString(),
                "-genkeypair",
                "-alias",
                "server",
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-dname",
                "CN=" + HOST,
                "-ext",
                "SAN=dns:" + HOST,
                "-validity",
                "2",
                "-storetype",
                "PKCS12",
                "-keystore",
                keystore.toString(),
                "-storepass",
                new String(PASSWORD))
            .redirectErrorStream(true)
            .start();
    String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(p.waitFor(60, TimeUnit.SECONDS)).isTrue();
    assertThat(p.exitValue()).as(output).isZero();

    KeyStore keys = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(keystore)) {
      keys.load(in, PASSWORD);
    }
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(keys, PASSWORD);
    serverTls = SSLContext.getInstance("TLS");
    serverTls.init(kmf.getKeyManagers(), null, null);

    KeyStore trust = KeyStore.getInstance("PKCS12");
    trust.load(null, null);
    trust.setCertificateEntry("server", keys.getCertificate("server"));
    TrustManagerFactory tmf =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    tmf.init(trust);
    SSLContext client = SSLContext.getInstance("TLS");
    client.init(null, tmf.getTrustManagers(), null);
    trustingClient = client.getSocketFactory();
  }

  @AfterEach
  void stop() throws IOException {
    if (server != null) {
      server.close();
    }
    pool.shutdownNow();
  }

  record Seen(List<SNIServerName> serverNames, String requestHead) {}

  @Test
  void anHttpsRequestGoesToThePinnedAddressWithTheUrlHostAsSniAndHost() throws Exception {
    CompletableFuture<Seen> seen = serve();
    PinnedHttpClient client = new PinnedHttpClient(Duration.ofSeconds(5), trustingClient);

    try (PinnedHttpClient.Response r =
        client.send(
            "POST",
            target(HOST),
            Map.of("X-A", "1"),
            "{}".getBytes(StandardCharsets.UTF_8),
            deadline())) {
      assertThat(r.status()).isEqualTo(200);
      assertThat(new String(r.body().readAllBytes(), StandardCharsets.US_ASCII)).isEqualTo("ok");
    }
    Seen s = seen.get(10, TimeUnit.SECONDS);
    assertThat(s.serverNames()).containsExactly(new SNIHostName(HOST));
    assertThat(s.requestHead())
        .startsWith("POST /x HTTP/1.1\r\n")
        .contains("Host: " + HOST + ":" + server.getLocalPort() + "\r\n")
        .contains("Content-Length: 2\r\n");
  }

  @Test
  void aCertificateForAnotherHostIsRefusedEvenAtThePinnedAddress() {
    serve();
    PinnedHttpClient client = new PinnedHttpClient(Duration.ofSeconds(5), trustingClient);

    assertThatThrownBy(() -> client.get(target("other.test"), Map.of(), deadline()))
        .isInstanceOf(SSLHandshakeException.class);
  }

  @Test
  void anUntrustedCertificateIsRefused() {
    serve();
    PinnedHttpClient client = PinnedHttpClient.withDefaultTls(Duration.ofSeconds(5));

    assertThatThrownBy(() -> client.get(target(HOST), Map.of(), deadline()))
        .isInstanceOf(SSLHandshakeException.class);
  }

  private CompletableFuture<Seen> serve() {
    try {
      server =
          (SSLServerSocket)
              serverTls
                  .getServerSocketFactory()
                  .createServerSocket(0, 1, InetAddress.getLoopbackAddress());
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    CompletableFuture<Seen> seen = new CompletableFuture<>();
    pool.submit(() -> {
      try (SSLSocket s = (SSLSocket) server.accept()) {
        s.startHandshake();
        List<SNIServerName> names = ((ExtendedSSLSession) s.getSession()).getRequestedServerNames();
        String head = head(s.getInputStream());
        OutputStream out = s.getOutputStream();
        out.write(
            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes(StandardCharsets.US_ASCII));
        out.flush();
        seen.complete(new Seen(names, head));
      } catch (IOException e) {
        seen.completeExceptionally(e); // the client refused the handshake
      }
      return null;
    });
    return seen;
  }

  private static String head(InputStream in) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    int state = 0;
    int c;
    while (state < 4 && (c = in.read()) >= 0) {
      b.write(c);
      state = (c == '\r' && state % 2 == 0) || (c == '\n' && state % 2 == 1) ? state + 1 : 0;
    }
    return b.toString(StandardCharsets.ISO_8859_1);
  }

  private Target target(String host) {
    int port = server.getLocalPort();
    return new Target(
        URI.create("https://" + host + ":" + port + "/x"),
        host,
        port,
        List.of(InetAddress.getLoopbackAddress()));
  }

  private static long deadline() {
    return System.nanoTime() + Duration.ofSeconds(10).toNanos();
  }
}
