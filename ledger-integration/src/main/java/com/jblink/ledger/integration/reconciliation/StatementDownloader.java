package com.jblink.ledger.integration.reconciliation;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.common.exception.PayloadTooLargeException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fetches a statement for a URL upload (08 §5.1, 07 §10), a port of Blnk {@code downloadAndUpload}:
 * every hop passes the {@link UploadUrlGuard} (redirects are followed by hand, at most {@value
 * #MAX_REDIRECTS}), the body is streamed to a temporary file and capped at the upload limit, and
 * the whole fetch, body included, must finish within the timeout.
 *
 * <p>Residual risk: the HTTP client resolves the host again when it connects, so a DNS answer that
 * changes between the guard's lookup and the connection (DNS rebinding) is not caught here; the
 * whitelist limits this to hosts the operator trusts.
 */
public final class StatementDownloader {

  static final int MAX_REDIRECTS = 5;
  static final String PROCESSING_FAILED = "Failed to process upload";
  static final String TOO_LARGE = "upload exceeds the maximum allowed size";

  private static final Logger log = LoggerFactory.getLogger(StatementDownloader.class);

  private final UploadUrlGuard guard;
  private final Duration timeout;
  private final long maxBytes;
  private final HttpClient client;

  public StatementDownloader(UploadUrlGuard guard, Duration timeout, long maxBytes) {
    this.guard = guard;
    this.timeout = timeout;
    this.maxBytes = maxBytes;
    this.client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(timeout)
            .build();
  }

  /** A downloaded statement in a temporary file, deleted on {@link #close}. */
  public record Download(Path file, String filename) implements AutoCloseable {
    @Override
    public void close() {
      try {
        Files.deleteIfExists(file);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  /**
   * Downloads {@code rawUrl}.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code RECON_UPLOAD_URL_INVALID}
   *     or {@code RECON_UPLOAD_HOST_NOT_ALLOWED}
   * @throws PayloadTooLargeException when the body passes the upload limit
   * @throws InternalErrorException {@code RECON_UPLOAD_PROCESSING_FAILED} for a non-2xx answer, too
   *     many redirects, a timeout or a transport failure
   */
  public Download download(String rawUrl) {
    URI uri = guard.check(rawUrl);
    long deadline = System.nanoTime() + timeout.toNanos();
    for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
      HttpResponse<InputStream> response = send(uri, deadline);
      int status = response.statusCode();
      Optional<String> location = response.headers().firstValue("Location");
      if (status >= 300 && status < 400 && location.isPresent()) {
        closeQuietly(response.body());
        uri = guard.checkRedirect(uri, location.get());
        continue;
      }
      if (status < 200 || status >= 300) {
        closeQuietly(response.body());
        throw failed("upload URL answered " + status, null);
      }
      return new Download(save(response.body(), deadline), filename(uri));
    }
    throw failed("too many redirects", null);
  }

  private HttpResponse<InputStream> send(URI uri, long deadline) {
    HttpRequest request =
        HttpRequest.newBuilder(uri)
            .GET()
            .timeout(remaining(deadline))
            .header("User-Agent", "ledger-reconciliation/1.0")
            .build();
    try {
      return client.send(request, HttpResponse.BodyHandlers.ofInputStream());
    } catch (IOException e) {
      throw failed("fetching the upload URL failed", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw failed("fetching the upload URL was interrupted", e);
    }
  }

  /** Copies the body to a temporary file; a watchdog closes the stream at the deadline. */
  private Path save(InputStream body, long deadline) {
    Path file;
    try {
      file = Files.createTempFile("recon-upload-", ".tmp");
    } catch (IOException e) {
      closeQuietly(body);
      throw failed("creating a temporary file failed", e);
    }
    AtomicBoolean timedOut = new AtomicBoolean();
    Thread watchdog =
        Thread.ofVirtual()
            .start(() -> {
              try {
                Thread.sleep(Duration.ofNanos(Math.max(1, deadline - System.nanoTime())));
                timedOut.set(true);
                closeQuietly(body);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            });
    try (InputStream in = body;
        OutputStream out = Files.newOutputStream(file)) {
      byte[] buffer = new byte[64 * 1024];
      long total = 0;
      int n;
      while ((n = in.read(buffer)) >= 0) {
        total += n;
        if (total > maxBytes) {
          throw new PayloadTooLargeException(TOO_LARGE);
        }
        out.write(buffer, 0, n);
      }
      if (timedOut.get()) {
        throw failed("the upload URL timed out", null);
      }
      return file;
    } catch (IOException e) {
      deleteQuietly(file);
      throw failed(timedOut.get() ? "the upload URL timed out" : "reading the upload failed", e);
    } catch (RuntimeException e) {
      deleteQuietly(file);
      throw e;
    } finally {
      watchdog.interrupt();
    }
  }

  private static String filename(URI uri) {
    String path = uri.getPath();
    if (path == null) {
      return "download";
    }
    String name = path.substring(path.lastIndexOf('/') + 1);
    return name.isEmpty() ? "download" : name;
  }

  private static Duration remaining(long deadline) {
    long nanos = deadline - System.nanoTime();
    if (nanos <= 0) {
      throw failed("the upload URL timed out", null);
    }
    return Duration.ofNanos(nanos);
  }

  private static InternalErrorException failed(
      String reason, @org.jspecify.annotations.Nullable Throwable cause) {
    log.warn("reconciliation URL upload failed: {}", reason);
    return new InternalErrorException(
        ErrorCode.RECON_UPLOAD_PROCESSING_FAILED, PROCESSING_FAILED, null, cause);
  }

  private static void closeQuietly(InputStream in) {
    try {
      in.close();
    } catch (IOException ignored) {
      // best effort
    }
  }

  private static void deleteQuietly(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException ignored) {
      // best effort
    }
  }
}
