/**
 * Database backups (08 §9): {@code pg_dump} 18 run as {@code ledger_admin}, written to {@code
 * ledger.backup.dir} or streamed to S3 (MinIO locally) with a multipart upload, behind {@link
 * com.jblink.ledger.service.BackupService}.
 */
@NullMarked
package com.jblink.ledger.integration.backup;

import org.jspecify.annotations.NullMarked;
