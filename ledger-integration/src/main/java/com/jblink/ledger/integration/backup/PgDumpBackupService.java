package com.jblink.ledger.integration.backup;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.integration.backup.PgDump.BackupFailure;
import com.jblink.ledger.service.BackupService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link BackupService} with {@code pg_dump} (08 §9; Jblink {@code BackupToDisk}, {@code
 * BackupToS3}). A dump is named {@code <database>-<HHmmss>.sql} under a {@code yyyy-MM-dd} (UTC)
 * directory, on disk or as the object key. A disk dump is written to a temporary name and moved
 * into place, so a failed dump leaves no file; an S3 dump is streamed straight from {@code
 * pg_dump}'s output, never staged.
 */
final class PgDumpBackupService implements BackupService, AutoCloseable {

  static final String FAILED = "error creating backup";
  static final String OWNER_ONLY_DIR = "rwx------";
  static final String OWNER_ONLY_FILE = "rw-------";

  private static final Logger log = LoggerFactory.getLogger(PgDumpBackupService.class);
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss");

  private final BackupProperties properties;
  private final PgConnection connection;
  private final @Nullable S3StreamUploader s3;
  private final Clock clock;

  PgDumpBackupService(
      BackupProperties properties,
      PgConnection connection,
      @Nullable S3StreamUploader s3,
      Clock clock) {
    this.properties = properties;
    this.connection = connection;
    this.s3 = s3;
    this.clock = clock;
  }

  @Override
  public void backup(Target target, String principal) {
    long started = System.nanoTime();
    String name = name();
    String label = target == Target.DISK ? "dir" : "s3";
    try {
      switch (target) {
        case DISK -> toDisk(name);
        case S3 -> toS3(name);
      }
    } catch (BackupFailure e) {
      log.error("backup to {} failed: {}", label, e.getMessage());
      audit(principal, label, "failure", started);
      throw new InternalErrorException(ErrorCode.ADMIN_BACKUP_FAILED, FAILED, null, e);
    } catch (RuntimeException e) {
      log.error("backup to {} failed", label, e);
      audit(principal, label, "failure", started);
      throw new InternalErrorException(ErrorCode.ADMIN_BACKUP_FAILED, FAILED, null, e);
    }
    log.info("backup written to {} as {}", label, name);
    audit(principal, label, "success", started);
  }

  private void toDisk(String name) {
    Path file = properties.dir().resolve(name);
    Path partial = file.resolveSibling("." + file.getFileName() + ".partial");
    try {
      Files.createDirectories(file.getParent(), ownerOnly(file, OWNER_ONLY_DIR));
    } catch (IOException e) {
      throw BackupFailure.of("the backup directory could not be created", e);
    }
    if (!Files.isWritable(file.getParent())) {
      throw new BackupFailure("the backup directory is not writable");
    }
    try {
      // A full dump is private: create it rw------- before pg_dump writes into it.
      Files.deleteIfExists(partial);
      Files.createFile(partial, ownerOnly(partial, OWNER_ONLY_FILE));
      try (PgDump dump = start(ProcessBuilder.Redirect.to(partial.toFile()))) {
        dump.awaitSuccess();
      }
      if (Files.size(partial) == 0) {
        throw new BackupFailure("pg_dump wrote an empty dump");
      }
      Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      throw BackupFailure.of("writing the dump failed", e);
    } finally {
      deleteQuietly(partial);
    }
  }

  /** The permissions to create {@code path} with: {@code permissions} where POSIX, else none. */
  private static FileAttribute<?>[] ownerOnly(Path path, String permissions) {
    if (!path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      return new FileAttribute<?>[0];
    }
    return new FileAttribute<?>[] {
      PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(permissions))
    };
  }

  private void toS3(String name) {
    S3StreamUploader uploader = s3;
    if (uploader == null) {
      throw new BackupFailure("ledger.backup.s3.bucket is not configured");
    }
    String key = properties.s3().prefix() + name;
    try (PgDump dump = start(ProcessBuilder.Redirect.PIPE);
        InputStream out = dump.output()) {
      uploader.upload(key, out, dump::awaitSuccess);
    } catch (IOException e) {
      throw BackupFailure.of("reading the pg_dump output failed", e);
    }
  }

  private PgDump start(ProcessBuilder.Redirect stdout) {
    try {
      return PgDump.start(properties.pgDumpCommand(), connection, stdout, properties.timeout());
    } catch (IOException e) {
      throw BackupFailure.of("pg_dump could not be started", e);
    }
  }

  /** Closes the S3 client, if any. */
  @Override
  public void close() {
    if (s3 != null) {
      s3.close();
    }
  }

  private String name() {
    ZonedDateTime now = clock.instant().atZone(ZoneOffset.UTC);
    return DAY.format(now) + "/" + connection.database() + "-" + TIME.format(now) + ".sql";
  }

  private static void audit(String principal, String target, String outcome, long started) {
    AuditLog event =
        AuditLog.event("backup")
            .with("principal", principal)
            .with("target", target)
            .with("outcome", outcome)
            .with("duration_ms", (System.nanoTime() - started) / 1_000_000);
    if (outcome.equals("success")) {
      event.info();
    } else {
      event.with("reason", ErrorCode.ADMIN_BACKUP_FAILED).warn();
    }
  }

  private static void deleteQuietly(Path path) {
    try {
      Files.deleteIfExists(path);
    } catch (IOException e) {
      log.warn("could not delete {}: {}", path, e.getMessage());
    }
  }
}
