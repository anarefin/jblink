package com.jblink.ledger.integration.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.service.BackupService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * {@code GET /backup} behind {@link BackupService} (08 §9), with a shell script standing in for
 * {@code pg_dump}: the dump lands in {@code ledger.backup.dir}, the password reaches the process
 * only through its environment, and every failure is {@code ADMIN_BACKUP_FAILED}.
 */
@ExtendWith(OutputCaptureExtension.class)
class PgDumpBackupServiceTest {

  static final String PASSWORD = "s3cr3t-admin-password";
  static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-28T09:15:30Z"), ZoneOffset.UTC);
  static final PgConnection DB =
      PgConnection.fromJdbcUrl(
          "jdbc:postgresql://db.internal:6543/ledger?sslmode=disable", "ledger_admin", PASSWORD);

  @TempDir Path tmp;

  @Test
  void aDiskBackupWritesTheDumpUnderTheDayDirectory() throws IOException {
    Path script = script("echo \"-- dump of $PGDATABASE as $PGUSER\"; echo 'CREATE TABLE t();'");
    Path dir = tmp.resolve("backups");

    service(script, dir).backup(BackupService.Target.DISK, "platform_admin");

    Path dump = dir.resolve("2026-11-28").resolve("ledger-091530.sql");
    assertThat(dump).exists();
    assertThat(Files.readString(dump))
        .isEqualTo("-- dump of ledger as ledger_admin\nCREATE TABLE t();\n");
    try (Stream<Path> files = Files.list(dump.getParent())) {
      assertThat(files).containsExactly(dump);
    }
  }

  @Test
  void theConnectionReachesPgDumpThroughItsEnvironmentAndNeverItsArguments() throws IOException {
    Path seen = tmp.resolve("seen");
    Path script =
        script(
            "printf 'args=%s\\n' \"$*\" > '"
                + seen
                + "'; printf 'env=%s:%s/%s %s %s\\n' \"$PGHOST\" \"$PGPORT\" \"$PGDATABASE\""
                + " \"$PGUSER\" \"$PGPASSWORD\" >> '"
                + seen
                + "'; echo dump");

    service(script, tmp.resolve("b")).backup(BackupService.Target.DISK, "platform_admin");

    List<String> lines = Files.readAllLines(seen);
    assertThat(lines.get(0)).doesNotContain(PASSWORD).doesNotContain("ledger_admin");
    assertThat(lines.get(1)).isEqualTo("env=db.internal:6543/ledger ledger_admin " + PASSWORD);
  }

  @Test
  void aNonZeroExitIsAdminBackupFailedAndLeavesNoFile(CapturedOutput output) throws IOException {
    Path script = script("echo 'partial'; echo 'pg_dump: error: connection failed' >&2; exit 3");
    Path dir = tmp.resolve("backups");

    assertBackupFailed(() -> service(script, dir).backup(BackupService.Target.DISK, "admin"));

    try (Stream<Path> files = Files.walk(dir)) {
      assertThat(files.filter(Files::isRegularFile)).isEmpty();
    }
    assertThat(output).contains("connection failed").doesNotContain(PASSWORD);
    assertThat(output)
        .contains("audit event=backup principal=admin target=dir outcome=failure")
        .contains("duration_ms=");
  }

  // A full dump is private to the service user: rwx------ directories, rw------- files.
  @Test
  void theDumpAndItsDirectoriesAreOwnerOnly() throws IOException {
    Path script = script("echo dump");
    Path dir = tmp.resolve("private").resolve("backups");

    service(script, dir).backup(BackupService.Target.DISK, "platform_admin");

    Path day = dir.resolve("2026-11-28");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)))
        .isEqualTo("rwx------");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(day)))
        .isEqualTo("rwx------");
    assertThat(
            PosixFilePermissions.toString(
                Files.getPosixFilePermissions(day.resolve("ledger-091530.sql"))))
        .isEqualTo("rw-------");
  }

  // A hung pg_dump (and anything it started) is killed at ledger.backup.timeout.
  @Test
  void aHungDumpIsKilledAtTheTimeout(CapturedOutput output) throws IOException {
    Path script = script("echo start; sleep 60; echo never");
    Path dir = tmp.resolve("backups");
    BackupProperties properties =
        BackupProperties.defaults()
            .withDir(dir)
            .withPgDumpCommand(List.of(script.toString()))
            .withTimeout(java.time.Duration.ofSeconds(1));
    long started = System.nanoTime();

    assertBackupFailed(() ->
        new PgDumpBackupService(properties, DB, null, CLOCK)
            .backup(BackupService.Target.DISK, "admin"));

    assertThat(java.time.Duration.ofNanos(System.nanoTime() - started))
        .isLessThan(java.time.Duration.ofSeconds(20));
    assertThat(output).contains("pg_dump did not finish within PT1S");
    try (Stream<Path> files = Files.walk(dir)) {
      assertThat(files.filter(Files::isRegularFile)).isEmpty();
    }
  }

  // Jblink TestBackupToDisk_NoFileProduced: pg_dump "succeeding" without a dump is a failure.
  @Test
  void anEmptyDumpIsAdminBackupFailed() throws IOException {
    Path script = script("exit 0");
    Path dir = tmp.resolve("backups");

    assertBackupFailed(() -> service(script, dir).backup(BackupService.Target.DISK, "admin"));

    try (Stream<Path> files = Files.walk(dir)) {
      assertThat(files.filter(Files::isRegularFile)).isEmpty();
    }
  }

  // Jblink TestBackupManager_BackupToDisk_InvalidDSN: refused at start-up, without echoing the URL.
  @Test
  void aNonPostgresUrlIsRefusedWithoutEchoingIt() {
    assertThatThrownBy(() ->
            PgConnection.fromJdbcUrl("jdbc:mysql://u:hunter2@db/ledger", "ledger_admin", PASSWORD))
        .isInstanceOf(IllegalArgumentException.class)
        .message()
        .doesNotContain("hunter2");
  }

  @Test
  void anUnwritableDirectoryFailsBeforePgDumpRuns() throws IOException {
    Path ran = tmp.resolve("ran");
    Path script = script("touch '" + ran + "'; echo dump");
    Path notADirectory = Files.writeString(tmp.resolve("file"), "x");

    assertBackupFailed(() ->
        service(script, notADirectory.resolve("sub")).backup(BackupService.Target.DISK, "admin"));

    assertThat(ran).doesNotExist();
  }

  @Test
  void aSuccessfulBackupIsAudited(CapturedOutput output) throws IOException {
    Path script = script("echo dump");

    service(script, tmp.resolve("b")).backup(BackupService.Target.DISK, "platform_admin");

    assertThat(output)
        .contains("audit event=backup principal=platform_admin target=dir outcome=success")
        .contains("duration_ms=");
  }

  @Test
  void anS3BackupWithoutABucketIsAdminBackupFailed() throws IOException {
    Path script = script("echo dump");

    assertBackupFailed(
        () -> service(script, tmp.resolve("b")).backup(BackupService.Target.S3, "platform_admin"));
  }

  private static void assertBackupFailed(org.assertj.core.api.ThrowableAssert.ThrowingCallable c) {
    assertThatThrownBy(c)
        .isInstanceOfSatisfying(
            InternalErrorException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.ADMIN_BACKUP_FAILED))
        .hasMessage("error creating backup");
  }

  private PgDumpBackupService service(Path script, Path dir) {
    BackupProperties properties =
        BackupProperties.defaults().withDir(dir).withPgDumpCommand(List.of(script.toString()));
    return new PgDumpBackupService(properties, DB, null, CLOCK);
  }

  private Path script(String body) throws IOException {
    Path script = tmp.resolve("pg_dump-" + System.nanoTime() + ".sh");
    Files.writeString(script, "#!/bin/sh\n" + body + "\n", StandardCharsets.UTF_8);
    Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
    return script;
  }
}
