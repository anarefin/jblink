package com.jblink.ledger.integration.backup;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * One {@code pg_dump} child process writing a plain SQL dump of the whole database to its standard
 * output. The connection is handed over in the libpq environment, so neither the password nor the
 * user appears in the process list. Standard error is drained in the background and its tail kept
 * for the failure message (pg_dump never prints the password).
 */
final class PgDump implements AutoCloseable {

  static final List<String> ARGUMENTS = List.of("--no-password", "--format=plain");
  private static final int STDERR_TAIL = 4096;

  private final Process process;
  private final Thread stderrReader;
  private final StderrTail stderr = new StderrTail();
  private final Duration timeout;

  private volatile boolean timedOut;

  private PgDump(Process process, Duration timeout) {
    this.process = process;
    this.timeout = timeout;
    this.stderrReader = Thread.ofVirtual().name("pg_dump-stderr").start(this::drainStderr);
    // The watchdog: a reader blocked on the dump's output never reaches awaitSuccess, so the
    // timeout is enforced from here. Killing the process tree closes its output and ends the read.
    process
        .onExit()
        .orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
        .exceptionally(e -> {
          timedOut = true;
          kill();
          return process;
        });
  }

  /**
   * Starts {@code command} (the executable and its leading arguments) plus {@link #ARGUMENTS}.
   *
   * @param stdout where the dump goes: a file, or {@link ProcessBuilder.Redirect#PIPE} to stream it
   *     from {@link #output()}
   */
  static PgDump start(
      List<String> command,
      PgConnection connection,
      ProcessBuilder.Redirect stdout,
      Duration timeout)
      throws IOException {
    List<String> argv = new ArrayList<>(command);
    argv.addAll(ARGUMENTS);
    ProcessBuilder builder = new ProcessBuilder(argv).redirectOutput(stdout);
    builder.redirectInput(ProcessBuilder.Redirect.from(nullDevice()));
    Map<String, String> env = builder.environment();
    env.keySet().removeIf(k -> k.startsWith("PG"));
    env.putAll(connection.environment());
    return new PgDump(builder.start(), timeout);
  }

  /** The dump, when started with {@link ProcessBuilder.Redirect#PIPE}. */
  InputStream output() {
    return process.getInputStream();
  }

  /**
   * Waits for {@code pg_dump} to exit (killing it after the timeout).
   *
   * @throws BackupFailure when it does not exit with 0
   */
  void awaitSuccess() {
    try {
      // The watchdog kills the dump at the timeout; the extra margin only guards against a
      // process that survives being killed.
      if (!process.waitFor(timeout.toMillis() + 30_000, TimeUnit.MILLISECONDS)) {
        timedOut = true;
        kill();
      }
      stderrReader.join(Duration.ofSeconds(5));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      kill();
      throw new BackupFailure("interrupted while waiting for pg_dump", e);
    }
    if (timedOut) {
      throw new BackupFailure("pg_dump did not finish within " + timeout);
    }
    int exit = process.exitValue();
    if (exit != 0) {
      throw new BackupFailure("pg_dump exited with " + exit + ": " + stderr.text());
    }
  }

  /** Kills a dump that is still running (after a failed upload, for example). */
  @Override
  public void close() {
    kill();
  }

  /** Kills the dump and anything it started (a wrapper's child would keep its output open). */
  private void kill() {
    process.descendants().forEach(ProcessHandle::destroyForcibly);
    if (process.isAlive()) {
      process.destroyForcibly();
    }
  }

  private void drainStderr() {
    try (InputStream in = process.getErrorStream()) {
      byte[] buffer = new byte[1024];
      int n;
      while ((n = in.read(buffer)) >= 0) {
        stderr.write(buffer, n);
      }
    } catch (IOException e) {
      // The process went away; whatever was read is kept.
    }
  }

  private static java.io.File nullDevice() {
    return new java.io.File(
        System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win")
            ? "NUL"
            : "/dev/null");
  }

  /** The last {@value #STDERR_TAIL} bytes of standard error. */
  private static final class StderrTail {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

    synchronized void write(byte[] buffer, int n) {
      bytes.write(buffer, 0, n);
      if (bytes.size() > 2 * STDERR_TAIL) {
        byte[] all = bytes.toByteArray();
        bytes.reset();
        bytes.write(all, all.length - STDERR_TAIL, STDERR_TAIL);
      }
    }

    synchronized String text() {
      byte[] all = bytes.toByteArray();
      int from = Math.max(0, all.length - STDERR_TAIL);
      return new String(all, from, all.length - from, StandardCharsets.UTF_8).strip();
    }
  }

  /** A backup step that failed; its message is logged and never shown to the caller. */
  static final class BackupFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;

    BackupFailure(String message) {
      super(message);
    }

    BackupFailure(String message, Throwable cause) {
      super(message, cause);
    }

    static BackupFailure of(String message, IOException cause) {
      return new BackupFailure(message + ": " + cause.getMessage(), cause);
    }
  }
}
