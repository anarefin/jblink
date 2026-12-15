package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.integration.reconciliation.ReconciliationUrlUploads;
import com.jblink.ledger.service.MatchingRuleService;
import com.jblink.ledger.service.ReconciliationService;
import com.jblink.ledger.service.ReconciliationUploadService;
import com.jblink.ledger.service.model.UploadResult;
import com.jblink.ledger.web.dto.request.InstantReconciliationRequest;
import com.jblink.ledger.web.dto.request.MatchingRuleRequest;
import com.jblink.ledger.web.dto.request.StartReconciliationRequest;
import com.jblink.ledger.web.dto.request.UploadUrlRequest;
import com.jblink.ledger.web.dto.response.MatchingRuleResponse;
import com.jblink.ledger.web.dto.response.ReconciliationResponse;
import com.jblink.ledger.web.dto.response.UploadResponse;
import com.jblink.ledger.web.mapper.ReconciliationMapper;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Reconciliation uploads and matching rules (05 §11, 08 §5.1–5.2), a port of Jblink {@code
 * api/reconciliation_api.go}. Runs ({@code /reconciliation/start}, {@code /start-instant} and
 * {@code GET /reconciliation/{id}}) are ticket 36: starting answers at once with the new
 * reconciliation id, and a worker processes the run asynchronously.
 *
 * <p>{@code POST /reconciliation/upload} takes a multipart {@code file} (it wins over a {@code url}
 * field, as in Jblink), or a {@code url} as a multipart or URL-encoded form field or a JSON body.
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
  private final ReconciliationService reconciliations;

  public ReconciliationController(
      ReconciliationUploadService uploads,
      ReconciliationUrlUploads urlUploads,
      MatchingRuleService rules,
      ReconciliationService reconciliations) {
    this.uploads = uploads;
    this.urlUploads = urlUploads;
    this.rules = rules;
    this.reconciliations = reconciliations;
  }

  static final String START_FAILED = "Failed to start reconciliation";
  static final String INSTANT_START_FAILED = "Failed to start instant reconciliation";

  @PostMapping("/start")
  public ResponseEntity<Map<String, String>> start(
      @RequestBody StartReconciliationRequest request) {
    String uploadId = request.uploadId();
    if (uploadId == null || uploadId.isBlank()) {
      throw new ValidationException(ErrorCode.GEN_MALFORMED_REQUEST, "upload_id is required");
    }
    String strategy = request.strategy();
    if (strategy == null || strategy.isBlank()) {
      throw new ValidationException(ErrorCode.GEN_MALFORMED_REQUEST, "strategy is required");
    }
    return started(
        () -> reconciliations.start(uploadId, ReconciliationMapper.toModel(request)), START_FAILED);
  }

  @PostMapping("/start-instant")
  public ResponseEntity<Map<String, String>> startInstant(
      @RequestBody InstantReconciliationRequest request) {
    List<InstantReconciliationRequest.ExternalTransaction> externals =
        request.externalTransactions();
    if (externals == null || externals.isEmpty()) {
      throw new ValidationException(
          ErrorCode.RECON_EXTERNAL_TXNS_REQUIRED, "external_transactions is required");
    }
    return started(
        () ->
            reconciliations.startInstant(
                ReconciliationMapper.toRecords(externals), ReconciliationMapper.toModel(request)),
        INSTANT_START_FAILED);
  }

  @GetMapping("/{id}")
  public ResponseEntity<ReconciliationResponse> get(@PathVariable String id) {
    return ResponseEntity.ok(ReconciliationMapper.toResponse(reconciliations.get(id)));
  }

  /** Any unexpected failure while recording the run is 500 {@code RECON_START_FAILED}. */
  private static ResponseEntity<Map<String, String>> started(
      Supplier<String> start, String failure) {
    try {
      return ResponseEntity.ok(Map.of("reconciliation_id", start.get()));
    } catch (LedgerException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new InternalErrorException(ErrorCode.RECON_START_FAILED, failure, null, e);
    }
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
