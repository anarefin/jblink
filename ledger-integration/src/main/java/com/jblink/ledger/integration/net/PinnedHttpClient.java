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
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.jspecify.annotations.Nullable;

/**
 * A minimal HTTP/1.1 GET client that connects only to the addresses an {@link OutboundUrlGuard}
 * approved (07 §10). The host is never resolved again, so a DNS answer that changes after the check
 * (DNS rebinding) cannot redirect the connection. The {@code Host} header, TLS SNI and the
 * certificate's host-name check all use the host from the URL. Redirects are never followed here;
 * the caller re-checks each {@code Location} with {@link OutboundUrlGuard#checkRedirect}.
 *
 * <p>One request per connection ({@code Connection: close}), {@code identity} encoding, bodies
 * framed by {@code Content-Length}, {@code chunked} or end of stream. Status line and headers are
 * capped ({@value #MAX_LINE} bytes per line, {@value #MAX_HEADERS} headers).
 */
public final class PinnedHttpClient {

  static final int MAX_LINE = 8 * 1024;
  static final int MAX_HEADERS = 100;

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
   * @param readTimeout the socket read timeout for every read, headers and body
   */
  public Response get(Target target, Map<String, String> headers, Duration readTimeout)
      throws IOException {
    Socket socket = connect(target.addresses(), target.port());
    try {
      socket.setSoTimeout(Math.toIntExact(Math.max(1, readTimeout.toMillis())));
      if (target.isHttps()) {
        socket = startTls(socket, target);
      }
      OutputStream out = socket.getOutputStream();
      out.write(request(target, headers).getBytes(StandardCharsets.ISO_8859_1));
      out.flush();
      return read(socket);
    } catch (IOException | RuntimeException e) {
      socket.close();
      throw e;
    }
  }

  private Socket connect(List<InetAddress> addresses, int port) throws IOException {
    @Nullable IOException last = null;
    int timeout = Math.toIntExact(Math.max(1, connectTimeout.toMillis()));
    for (InetAddress address : addresses) {
      Socket socket = new Socket();
      try {
        socket.connect(new InetSocketAddress(address, port), timeout);
        return socket;
      } catch (IOException e) {
        socket.close();
        last = e;
      }
    }
    throw last != null ? last : new IOException("no address to connect to");
  }

  private SSLSocket startTls(Socket raw, Target target) throws IOException {
    SSLSocket ssl = (SSLSocket) tls.createSocket(raw, target.host(), target.port(), true);
    SSLParameters params = ssl.getSSLParameters();
    params.setEndpointIdentificationAlgorithm("HTTPS");
    if (!isIpLiteral(target.host())) {
      params.setServerNames(List.of(new SNIHostName(target.host())));
    }
    ssl.setSSLParameters(params);
    ssl.startHandshake();
    return ssl;
  }

  private static String request(Target target, Map<String, String> headers) {
    URI uri = target.uri();
    String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
    String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
    String host = target.host().contains(":") ? "[" + target.host() + "]" : target.host();
    StringBuilder b = new StringBuilder();
    b.append("GET ").append(path).append(query).append(" HTTP/1.1\r\n");
    b.append("Host: ").append(host);
    if (uri.getPort() != -1) {
      b.append(':').append(uri.getPort());
    }
    b.append("\r\n");
    for (Map.Entry<String, String> h : headers.entrySet()) {
      if (h.getKey().indexOf('\r') >= 0
          || h.getKey().indexOf('\n') >= 0
          || h.getValue().indexOf('\r') >= 0
          || h.getValue().indexOf('\n') >= 0) {
        throw new IllegalArgumentException("header contains a line break");
      }
      b.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");
    }
    b.append("Accept-Encoding: identity\r\nConnection: close\r\n\r\n");
    return b.toString();
  }

  private static Response read(Socket socket) throws IOException {
    InputStream in = new BufferedInputStream(socket.getInputStream());
    while (true) {
      String statusLine = line(in);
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
      Map<String, String> headers = headers(in);
      if (status >= 100 && status < 200) {
        continue; // interim response (100 Continue): the real one follows
      }
      return new Response(status, headers, body(in, headers), socket);
    }
  }

  private static Map<String, String> headers(InputStream in) throws IOException {
    Map<String, String> headers = new LinkedHashMap<>();
    for (int i = 0; ; i++) {
      String line = line(in);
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
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    while (true) {
      int c = in.read();
      if (c < 0) {
        throw new IOException("connection closed inside the HTTP head");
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
