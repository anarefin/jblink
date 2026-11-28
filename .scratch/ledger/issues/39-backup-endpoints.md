# 39: Backup endpoints to S3/MinIO

**What to build:** A platform admin can take a full logical backup of the ledger database with `GET /backup`, which writes a `pg_dump` file to the configured backup directory, or `GET /backup-s3`, which streams the dump to an S3 bucket (MinIO in the laptop compose setup). Tenant callers cannot trigger backups. These endpoints exist for Blnk parity; production should rely on managed Postgres point-in-time recovery.

**Blocked by:** 03: Tenants, RLS and master-key auth

**Status:** ready-for-agent

- [ ] WHEN a platform admin (JWT role `platform_admin`, or `X-Platform-Key` in the local profile) calls `GET /backup` THE SYSTEM SHALL run `pg_dump` 18 as a subprocess with the `ledger_admin` DB role, write the dump to `ledger.backup.dir`, and return 200 `"backup successful"` (08 §9, 05 §12, 07 §1).
- [ ] WHEN a platform admin calls `GET /backup-s3` THE SYSTEM SHALL stream the `pg_dump` output to the bucket in `ledger.backup.s3.*` using S3 multipart upload (path-style addressing when configured) without staging the whole dump in memory, and return 200 `"backup successful"` (08 §9, 09 §1.1).
- [ ] WHEN a tenant master key, tenant API key (whatever its scopes) or tenant JWT calls either endpoint THE SYSTEM SHALL refuse it with 403 and not run `pg_dump` (05 §12, 07 §1).
- [ ] WHEN `pg_dump` exits non-zero, the backup directory is not writable, or the S3 upload fails THE SYSTEM SHALL return 500 `ADMIN_BACKUP_FAILED`, abort any partial multipart upload, and log the cause with the request ID but without credentials or DSN passwords (06 §1, 06 §3).
- [ ] S3 credentials SHALL come from the standard AWS credential chain or environment variables, never from committed YAML; the legacy `BLNK_S3_*` and `BLNK_AWS_*` variables SHALL map onto `ledger.backup.s3.*` (09 §1.1, 07 §11).
- [ ] Every backup attempt SHALL write a structured audit log entry with principal, target (dir or S3), outcome and duration (07 §11).
- [ ] The runtime image SHALL contain a `pg_dump` 18 binary, and the compose setup SHALL provide a MinIO bucket for `/backup-s3` (08 §9, A-13).
- [ ] Tests: an integration test against Testcontainers PG and MinIO that calls `/backup-s3`, downloads the object and restores it into a fresh database with matching row counts; `/backup` writes a non-empty file; the authorization test for tenant callers; a failure test returning `ADMIN_BACKUP_FAILED`.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
