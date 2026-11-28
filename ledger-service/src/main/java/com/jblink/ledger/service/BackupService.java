package com.jblink.ledger.service;

/**
 * Full logical backups of the ledger database for the platform admin (08 §9, 05 §12), a port of
 * Jblink {@code internal/pg-backups}. Kept for Jblink parity: production should rely on managed
 * PostgreSQL point-in-time recovery. Every attempt is audited (07 §11).
 */
public interface BackupService {

  /** Where a dump goes. */
  enum Target {
    /** A file under {@code ledger.backup.dir} ({@code GET /backup}). */
    DISK,
    /** An object in the {@code ledger.backup.s3.*} bucket ({@code GET /backup-s3}). */
    S3
  }

  /**
   * Dumps the whole database with {@code pg_dump} as {@code ledger_admin} to {@code target}.
   *
   * @param principal the audit label of the caller
   * @throws com.jblink.ledger.common.exception.InternalErrorException {@code ADMIN_BACKUP_FAILED}
   *     when {@code pg_dump} fails, the directory is not writable or the upload fails
   */
  void backup(Target target, String principal);
}
