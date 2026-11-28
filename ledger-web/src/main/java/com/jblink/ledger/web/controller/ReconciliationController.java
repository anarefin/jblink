package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.integration.reconciliation.ReconciliationUrlUploads;
import com.jblink.ledger.service.MatchingRuleService;
import com.jblink.ledger.service.ReconciliationUploadService;
import com.jblink.ledger.service.model.UploadResult;
import com.jblink.ledger.web.dto.request.MatchingRuleRequest;
import com.jblink.ledger.web.dto.request.UploadUrlRequest;
import com.jblink.ledger.web.dto.response.MatchingRuleResponse;
import com.jblink.ledger.web.dto.response.UploadResponse;
import com.jblink.ledger.web.mapper.ReconciliationMapper;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Reconciliation uploads and matching rules (05 §11, 08 §5.1–5.2), a port of Blnk {@code
 * api/reconciliation_api.go}. Runs ({@code /reconciliation/start…}) are ticket 36.
 *
 * <p>{@code POST /reconciliation/upload} takes a multipart {@code file} (it wins over a {@code url}
 * field, as in Blnk), or a {@code url} as a multipart or URL-encoded form field or a JSON body.
 * With neither it is 400 {@code RECON_UPLOAD_FAILED "File upload failed"}.
 */
@RestController
@Validated
@RequestMapping("/reconciliation")
public class ReconciliationController {

  static final String NO_FILE = "File upload failed";
  static final String RULE_DELETED = "Matching rule deleted successfully";

  private final ReconciliationUploadService uploads;
  private final ReconciliationUrlUploads urlUploads;
  private final MatchingRuleService rules;

  public ReconciliationController(
      ReconciliationUploadService uploads,
      ReconciliationUrlUploads urlUploads,
      MatchingRuleService rules) {
    this.uploads = uploads;
    this.urlUploads = urlUploads;
    this.rules = rules;
  }

  @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<UploadResponse> uploadMultipart(
      @RequestParam(name = "file", required = false) @Nullable MultipartFile file,
      @RequestParam(name = "source", required = false) @Nullable String source,
      @RequestParam(name = "url", required = false) @Nullable String url) {
    if (file != null) {
      try (InputStream in = file.getInputStream()) {
        return ok(uploads.upload(orEmpty(source), in, file.getOriginalFilename()));
      } catch (IOException e) {
        throw new InternalErrorException(
            ErrorCode.RECON_UPLOAD_PROCESSING_FAILED, "Failed to process upload", null, e);
      }
    }
    return fromUrl(url, source);
  }

  @PostMapping(value = "/upload", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  public ResponseEntity<UploadResponse> uploadForm(
      @RequestParam(name = "url", required = false) @Nullable String url,
      @RequestParam(name = "source", required = false) @Nullable String source) {
    return fromUrl(url, source);
  }

  @PostMapping(value = "/upload", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<UploadResponse> uploadJson(@RequestBody UploadUrlRequest request) {
    return fromUrl(request.url(), request.source());
  }

  /** Any other body (or none) carries neither a file nor a URL. */
  @PostMapping("/upload")
  public ResponseEntity<UploadResponse> uploadNothing() {
    throw new ValidationException(ErrorCode.RECON_UPLOAD_FAILED, NO_FILE);
  }

  @ApiResponse(responseCode = "201", description = "Created")
  @PostMapping("/matching-rules")
  public ResponseEntity<MatchingRuleResponse> createRule(@RequestBody MatchingRuleRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(ReconciliationMapper.toResponse(rules.create(ReconciliationMapper.toModel(request))));
  }

  @PutMapping("/matching-rules/{id}")
  public ResponseEntity<MatchingRuleResponse> updateRule(
      @PathVariable String id, @RequestBody MatchingRuleRequest request) {
    return ResponseEntity.ok(
        ReconciliationMapper.toResponse(rules.update(id, ReconciliationMapper.toModel(request))));
  }

  @DeleteMapping("/matching-rules/{id}")
  public ResponseEntity<Map<String, String>> deleteRule(@PathVariable String id) {
    rules.delete(id);
    return ResponseEntity.ok(Map.of("message", RULE_DELETED));
  }

  private ResponseEntity<UploadResponse> fromUrl(@Nullable String url, @Nullable String source) {
    if (url == null || url.isBlank()) {
      throw new ValidationException(ErrorCode.RECON_UPLOAD_FAILED, NO_FILE);
    }
    return ok(urlUploads.upload(url, orEmpty(source)));
  }

  private static ResponseEntity<UploadResponse> ok(UploadResult result) {
    return ResponseEntity.ok(ReconciliationMapper.toResponse(result));
  }

  private static String orEmpty(@Nullable String s) {
    return s == null ? "" : s;
  }
}
