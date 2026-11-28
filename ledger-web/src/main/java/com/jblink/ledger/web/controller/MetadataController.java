package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.MetadataService;
import com.jblink.ledger.web.dto.request.UpdateMetadataRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /{entity-id}/metadata} (05 §9), a port of Jblink {@code api/metadata.go}. Authorized
 * as resource {@code metadata} (07 §5); no other route has the shape {@code /{x}/metadata}.
 */
@RestController
@Validated
public class MetadataController {

  private final MetadataService metadata;

  public MetadataController(MetadataService metadata) {
    this.metadata = metadata;
  }

  /** 200 {@code {meta_data: <merged>}}. */
  @PostMapping("/{entityId}/metadata")
  public ResponseEntity<Map<String, Object>> update(
      @PathVariable String entityId, @Valid @RequestBody UpdateMetadataRequest request) {
    return ResponseEntity.ok(Map.of("meta_data", metadata.update(entityId, request.metaData())));
  }
}
