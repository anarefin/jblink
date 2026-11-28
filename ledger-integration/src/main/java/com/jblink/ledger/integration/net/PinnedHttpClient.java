package com.jblink.ledger.integration.net;

import com.jblink.ledger.integration.net.OutboundUrlGuard.Target;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.jspecify.annotations.Nullable;

/**
 * A minimal HTTP/1.1 client that connects only to the addresses an {@link OutboundUrlGuard}
 * approved (07 §10). The host is never resolved again, so a DNS answer that changes after the check
 * (DNS rebinding) cannot redirect the connection. The {@code Host} header, TLS SNI and the
 * certificate's host-name check all use the host from the URL. Redirects are never followed here;
 * the caller re-checks each {@code Location} with {@link OutboundUrlGuard#checkRedirect}.
 *
 * <p>One request per connection ({@code Connection: close}), {@code identity} encoding, bodies
 * framed by {@code Content-Length}, {@code chunked} or end of stream.
 *
 * <p>One deadline bounds the whole exchange: connect, TLS handshake, response head and body. Before
 * every read the socket timeout is set to the time left, and a read once it is gone fails. The head
 * is capped: at most {@value #MAX_INTERIM} interim (1xx) responses, {@value #MAX_HEAD_BYTES} bytes
 * in all (interim heads included), {@value #MAX_LINE} bytes per line, {@value #MAX_HEADERS}
 * headers.
 */
public final class PinnedHttpClient {

  static final int MAX_LINE = 8 * 1024;
  static final int MAX_HEADERS = 100;
  static final int MAX_INTERIM = 5;
  static final int MAX_HEAD_BYTES = 16 * 1024;

  private static final Set<String> FRAMING_HEADERS =
      Set.of("host", "content-length", "transfer-encoding", "connection", "accept-encoding");

  private final Duration connectTimeout;
  private final SSLSocketFactory tls;

  public PinnedHttpClient(Duration connectTimeout, SSLSocketFactory tls) {
    this.connectTimeout = connectTimeout;
    this.tls = tls;
  }

  /** With the JVM's default trust store. */
  public static PinnedHttpClient withDefaultTls(Duration connectTimeout) {
    return new PinnedHttpClient(connectTimeout, (SSLSocketFactory) SSLSocketFactory.getDefault());
  }

  /**
   * An HTTP response. {@link #body} reads only the body; closing it (or the response) closes the
   * connection, which also unblocks a read in progress on another thread.
   *
   * @param headers lower-case names, first value of each
   */
  public record Response(int status, Map<String, String> headers, InputStream body, Socket socket)
      implements Closeable {

    public Optional<String> header(String name) {
      return Optional.ofNullable(headers.get(name.toLowerCase(Locale.ROOT)));
    }

    @Override
    public void close() throws IOException {
      socket.close();
    }
  }

  /**
   * Sends {@code GET} to {@code target}, trying its approved addresses in order.
   *
   * @param deadline a {@link System#nanoTime()} instant by which connect, TLS, head and body must
   *     all be done; the returned body keeps enforcing it
   * @throws SocketTimeoutException once the deadline has passed
   */
  public Response get(Target target, Map<String, String> headers, long deadline)
      throws IOException {
    return send("GET", target, headers, null, deadline);
  }

  /**
   * Sends {@code method}, with {@code body} framed by {@code Content-Length} when there is one, to
   * {@code target} as {@link #get} does. Webhook and hook POSTs (07 §9, §10) go through here.
   */
  public Response send(
      String method,
      Target target,
      Map<String, String> headers,
      byte @Nullable [] body,
      long deadline)
      throws IOException {
    if (!method.matches("[A-Z]+")) {
      throw new IllegalArgumentException("invalid HTTP method");
    }
    Socket socket = connect(target.addresses(), target.port(), deadline);
    try {
      if (target.isHttps()) {
        socket = startTls(socket, target, deadline);
      }
      OutputStream out = socket.getOutputStream();
      setTimeout(socket, deadline);
      out.write(request(method, target, headers, body).getBytes(StandardCharsets.ISO_8859_1));
      if (body != null) {
        out.write(body);
      }
      out.flush();
      return read(socket, deadline);
    } catch (IOException | RuntimeException e) {
      socket.close();
      throw e;
    }
  }

  private Socket connect(List<InetAddress> addresses, int port, long deadline) throws IOException {
    @Nullable IOException last = null;
    for (InetAddress address : addresses) {
      int timeout = Math.min(millisLeft(deadline), Math.toIntExact(connectTimeout.toMillis()));
      Socket socket = new Socket();
      try {
        socket.connect(new InetSocketAddress(address, port), Math.max(1, timeout));
        return socket;
      } catch (IOException e) {
        socket.close();
        last = e;
      }
    }
    throw last != null ? last : new IOException("no address to connect to");
  }

  /**
   * The handshake reads the socket directly, so besides the per-read timeout a watchdog closes the
   * socket at the deadline: a server trickling handshake bytes cannot outlast it.
   */
  private SSLSocket startTls(Socket raw, Target target, long deadline) throws IOException {
    SSLSocket ssl = (SSLSocket) tls.createSocket(raw, target.host(), target.port(), true);
    SSLParameters params = ssl.getSSLParameters();
    params.setEndpointIdentificationAlgorithm("HTTPS");
    if (!isIpLiteral(target.host())) {
      params.setServerNames(List.of(new SNIHostName(target.host())));
    }
    ssl.setSSLParameters(params);
    setTimeout(ssl, deadline);
    Thread watchdog =
        Thread.ofVirtual()
            .start(() -> {
              try {
                Thread.sleep(Duration.ofNanos(Math.max(1, deadline - System.nanoTime())));
                ssl.close();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              } catch (IOException ignored) {
                // already closed
              }
            });
    try {
      ssl.startHandshake();
    } catch (IOException e) {
      if (System.nanoTime() - deadline >= 0) {
        throw timedOut();
      }
      throw e;
    } finally {
      watchdog.interrupt();
    }
    return ssl;
  }

  private static String request(
      String method, Target target, Map<String, String> headers, byte @Nullable [] body) {
    URI uri = target.uri();
    String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
    String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
    String host = target.host().contains(":") ? "[" + target.host() + "]" : target.host();
    StringBuilder b = new StringBuilder();
    b.append(method).append(' ').append(path).append(query).append(" HTTP/1.1\r\n");
    b.append("Host: ").append(host);
    if (uri.getPort() != -1) {
      b.append(':').append(uri.getPort());
    }
    b.append("\r\n");
    for (Map.Entry<String, String> h : headers.entrySet()) {
      if (FRAMING_HEADERS.contains(h.getKey().toLowerCase(Locale.ROOT))) {
        continue; // this client frames the message itself
      }
      if (h.getKey().indexOf('\r') >= 0
          || h.getKey().indexOf('\n') >= 0
          || h.getValue().indexOf('\r') >= 0
          || h.getValue().indexOf('\n') >= 0) {
        throw new IllegalArgumentException("header contains a line break");
      }
      b.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");
    }
    if (body != null) {
      b.append("Content-Length: ").append(body.length).append("\r\n");
    }
    b.append("Accept-Encoding: identity\r\nConnection: close\r\n\r\n");
    return b.toString();
  }

  private static Response read(Socket socket, long deadline) throws IOException {
    InputStream in =
        new BufferedInputStream(new DeadlineInputStream(socket, socket.getInputStream(), deadline));
    int[] headBudget = {MAX_HEAD_BYTES};
    for (int interim = 0; ; interim++) {
      if (interim > MAX_INTERIM) {
        throw new IOException("more than " + MAX_INTERIM + " interim (1xx) responses");
      }
      String statusLine = line(in, headBudget);
      String[] parts = statusLine.split(" ", 3);
      if (parts.length < 2 || !parts[0].startsWith("HTTP/1.")) {
        throw new IOException("malformed HTTP status line");
      }
      int status;
      try {
        status = Integer.parseInt(parts[1]);
      } catch (NumberFormatException e) {
        throw new IOException("malformed HTTP status code", e);
      }
      Map<String, String> headers = headers(in, headBudget);
      if (status >= 100 && status < 200) {
        continue; // interim response (100 Continue): the real one follows
      }
      return new Response(status, headers, body(in, headers), socket);
    }
  }

  private static Map<String, String> headers(InputStream in, int[] headBudget) throws IOException {
    Map<String, String> headers = new LinkedHashMap<>();
    for (int i = 0; ; i++) {
      String line = line(in, headBudget);
      if (line.isEmpty()) {
        return headers;
      }
      if (i >= MAX_HEADERS) {
        throw new IOException("too many HTTP headers");
      }
      int colon = line.indexOf(':');
      if (colon <= 0) {
        throw new IOException("malformed HTTP header");
      }
      headers.putIfAbsent(
          line.substring(0, colon).strip().toLowerCase(Locale.ROOT),
          line.substring(colon + 1).strip());
    }
  }

  private static InputStream body(InputStream in, Map<String, String> headers) throws IOException {
    String encoding = headers.getOrDefault("transfer-encoding", "").toLowerCase(Locale.ROOT);
    if (encoding.contains("chunked")) {
      return new ChunkedInputStream(in);
    }
    String length = headers.get("content-length");
    if (length != null) {
      try {
        long n = Long.parseLong(length.strip());
        if (n < 0) {
          throw new IOException("negative Content-Length");
        }
        return new BoundedInputStream(in, n);
      } catch (NumberFormatException e) {
        throw new IOException("malformed Content-Length", e);
      }
    }
    return in;
  }

  /** One CRLF- (or LF-) terminated line in ISO-8859-1, at most {@link #MAX_LINE} bytes. */
  static String line(InputStream in) throws IOException {
    return line(in, new int[] {Integer.MAX_VALUE});
  }

  /** As {@link #line(InputStream)}, also spending {@code budget[0]} bytes of the head cap. */
  static String line(InputStream in, int[] budget) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    while (true) {
      int c = in.read();
      if (c < 0) {
        throw new IOException("connection closed inside the HTTP head");
      }
      if (--budget[0] < 0) {
        throw new IOException("HTTP response head larger than " + MAX_HEAD_BYTES + " bytes");
      }
      if (c == '\n') {
        byte[] bytes = b.toByteArray();
        int n =
            bytes.length > 0 && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
        return new String(bytes, 0, n, StandardCharsets.ISO_8859_1);
      }
      if (b.size() >= MAX_LINE) {
        throw new IOException("HTTP head line too long");
      }
      b.write(c);
    }
  }

  private static int millisLeft(long deadline) throws SocketTimeoutException {
    long nanos = deadline - System.nanoTime();
    if (nanos <= 0) {
      throw timedOut();
    }
    return Math.toIntExact(Math.max(1, Math.min(Integer.MAX_VALUE, nanos / 1_000_000)));
  }

  private static void setTimeout(Socket socket, long deadline) throws IOException {
    socket.setSoTimeout(millisLeft(deadline));
  }

  private static SocketTimeoutException timedOut() {
    return new SocketTimeoutException("deadline passed");
  }

  /** Sets the socket timeout to the time left before every read; fails once none is left. */
  private static final class DeadlineInputStream extends FilterInputStream {

    private final Socket socket;
    private final long deadline;

    DeadlineInputStream(Socket socket, InputStream in, long deadline) {
      super(in);
      this.socket = socket;
      this.deadline = deadline;
    }

    @Override
    public int read() throws IOException {
      setTimeout(socket, deadline);
      return super.read();
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      setTimeout(socket, deadline);
      return super.read(b, off, len);
    }
  }

  private static boolean isIpLiteral(String host) {
    return host.contains(":") || host.matches("\\d{1,3}(\\.\\d{1,3}){3}");
  }

  /** A body of exactly {@code remaining} bytes. */
  private static final class BoundedInputStream extends FilterInputStream {

    private long remaining;

    BoundedInputStream(InputStream in, long length) {
      super(in);
      this.remaining = length;
    }

    @Override
    public int read() throws IOException {
      if (remaining <= 0) {
        return -1;
      }
      int c = super.read();
      if (c < 0) {
        throw new IOException("connection closed before the end of the body");
      }
      remaining--;
      return c;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (remaining <= 0) {
        return -1;
      }
      int n = super.read(b, off, (int) Math.min(len, remaining));
      if (n < 0) {
        throw new IOException("connection closed before the end of the body");
      }
      remaining -= n;
      return n;
    }
  }

  /** {@code Transfer-Encoding: chunked} (RFC 9112 §7.1); trailers are read and dropped. */
  private static final class ChunkedInputStream extends FilterInputStream {

    private long chunk;
    private boolean done;

    ChunkedInputStream(InputStream in) {
      super(in);
    }

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      int n = read(one, 0, 1);
      return n < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (done) {
        return -1;
      }
      if (chunk == 0 && !nextChunk()) {
        return -1;
      }
      int n = super.read(b, off, (int) Math.min(len, chunk));
      if (n < 0) {
        throw new IOException("connection closed inside a chunk");
      }
      chunk -= n;
      if (chunk == 0) {
        line(in); // the CRLF after the chunk data
      }
      return n;
    }

    private boolean nextChunk() throws IOException {
      String sizeLine = line(in);
      int semicolon = sizeLine.indexOf(';');
      String hex = (semicolon >= 0 ? sizeLine.substring(0, semicolon) : sizeLine).strip();
      try {
        chunk = Long.parseLong(hex, 16);
      } catch (NumberFormatException e) {
        throw new IOException("malformed chunk size", e);
      }
      if (chunk < 0) {
        throw new IOException("malformed chunk size");
      }
      if (chunk == 0) {
        while (!line(in).isEmpty()) {
          // trailer field, ignored
        }
        done = true;
        return false;
      }
      return true;
    }
  }
}
