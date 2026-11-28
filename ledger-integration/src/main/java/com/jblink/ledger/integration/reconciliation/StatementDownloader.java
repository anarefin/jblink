package com.jblink.ledger.integration.reconciliation;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.common.exception.PayloadTooLargeException;
import com.jblink.ledger.integration.net.OutboundUrlGuard.Target;
import com.jblink.ledger.integration.net.PinnedHttpClient;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fetches a statement for a URL upload (08 §5.1, 07 §10), a port of Jblink {@code
 * downloadAndUpload}:
 *
 * <ul>
 *   <li>every hop passes the {@link UploadUrlGuard}; redirects are followed here, by hand, at most
 *       {@value #MAX_REDIRECTS};
 *   <li>the {@link PinnedHttpClient} connects only to the addresses the guard approved for that
 *       hop, so the host is never resolved twice (no DNS-rebinding window), while the Host header,
 *       SNI and certificate check keep the URL's host;
 *   <li>the body is streamed to a temporary file and capped at the upload limit;
 *   <li>the whole fetch, connect, head and body, must finish within the timeout.
 * </ul>
 */
public final class StatementDownloader {

  static final int MAX_REDIRECTS = 5;
  static final String PROCESSING_FAILED = "Failed to process upload";
  static final String TOO_LARGE = "upload exceeds the maximum allowed size";

  private static final Logger log = LoggerFactory.getLogger(StatementDownloader.class);
  private static final Map<String, String> HEADERS =
      Map.of("User-Agent", "ledger-reconciliation/1.0", "Accept", "*/*");

  private final UploadUrlGuard guard;
  private final Duration timeout;
  private final long maxBytes;
  private final PinnedHttpClient client;

  public StatementDownloader(UploadUrlGuard guard, Duration timeout, long maxBytes) {
    this(guard, timeout, maxBytes, PinnedHttpClient.withDefaultTls(timeout));
  }

  public StatementDownloader(
      UploadUrlGuard guard, Duration timeout, long maxBytes, PinnedHttpClient client) {
    this.guard = guard;
    this.timeout = timeout;
    this.maxBytes = maxBytes;
    this.client = client;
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
    Target target = guard.check(rawUrl);
    long deadline = System.nanoTime() + timeout.toNanos();
    for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
      PinnedHttpClient.Response response = send(target, deadline);
      int status = response.status();
      Optional<String> location = response.header("Location");
      if (status >= 300 && status < 400 && location.isPresent()) {
        closeQuietly(response);
        target = guard.checkRedirect(target.uri(), location.get());
        continue;
      }
      if (status < 200 || status >= 300) {
        closeQuietly(response);
        throw failed("upload URL answered " + status, null);
      }
      return new Download(save(response, deadline), filename(target));
    }
    throw failed("too many redirects", null);
  }

  private PinnedHttpClient.Response send(Target target, long deadline) {
    try {
      remaining(deadline);
      return client.get(target, HEADERS, deadline);
    } catch (IOException e) {
      throw failed("fetching the upload URL failed", e);
    }
  }

  /** Copies the body to a temporary file; a watchdog closes the connection at the deadline. */
  private Path save(PinnedHttpClient.Response response, long deadline) {
    Path file;
    try {
      file = Files.createTempFile("recon-upload-", ".tmp");
    } catch (IOException e) {
      closeQuietly(response);
      throw failed("creating a temporary file failed", e);
    }
    AtomicBoolean timedOut = new AtomicBoolean();
    Thread watchdog =
        Thread.ofVirtual()
            .start(() -> {
              try {
                Thread.sleep(Duration.ofNanos(Math.max(1, deadline - System.nanoTime())));
                timedOut.set(true);
                closeQuietly(response);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            });
    try (response;
        InputStream in = response.body();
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

  private static String filename(Target target) {
    String path = target.uri().getPath();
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

  private static InternalErrorException failed(String reason, @Nullable Throwable cause) {
    log.warn("reconciliation URL upload failed: {}", reason);
    return new InternalErrorException(
        ErrorCode.RECON_UPLOAD_PROCESSING_FAILED, PROCESSING_FAILED, null, cause);
  }

  private static void closeQuietly(PinnedHttpClient.Response response) {
    try {
      response.close();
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
