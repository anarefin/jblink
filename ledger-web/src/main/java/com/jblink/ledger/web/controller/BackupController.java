package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.BackupService;
import com.jblink.ledger.web.advice.ErrorShape;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Database backups for the platform admin (05 §12, 08 §9; Jblink {@code api/admin.go}). Only the
 * platform admin reaches these paths (security filter chain); tenant credentials get 403. Both
 * answer the JSON string {@code "backup successful"}, as Jblink does.
 */
@RestController
@ErrorShape(ErrorShape.Shape.NESTED)
public class BackupController {

  static final String SUCCESSFUL = "\"backup successful\"";

  private final BackupService backups;

  public BackupController(BackupService backups) {
    this.backups = backups;
  }

  @GetMapping(path = "/backup", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<String> backup(Authentication caller) {
    backups.backup(BackupService.Target.DISK, caller.getName());
    return ResponseEntity.ok(SUCCESSFUL);
  }

  @GetMapping(path = "/backup-s3", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<String> backupS3(Authentication caller) {
    backups.backup(BackupService.Target.S3, caller.getName());
    return ResponseEntity.ok(SUCCESSFUL);
  }
}
