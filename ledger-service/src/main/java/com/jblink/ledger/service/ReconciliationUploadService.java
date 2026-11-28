package com.jblink.ledger.service;

import com.jblink.ledger.service.model.UploadResult;
import java.io.InputStream;
import org.jspecify.annotations.Nullable;

/**
 * External statement uploads of the bound tenant (08 §5.1, 05 §11), a port of Jblink {@code
 * reconciliation.go} {@code UploadExternalData}. Ticket 36 reads the stored rows by upload id.
 */
public interface ReconciliationUploadService {

  /** Rows are written in batches of this many (08 §5.1). */
  int BATCH_SIZE = 1_000;

  /**
   * Parses a CSV or JSON statement and stores every row under a new {@code upload_<uuidv7>}, all in
   * one transaction: either every row is stored or none.
   *
   * @param filename the client's file name, used only to tell CSV from JSON
   * @throws com.jblink.ledger.common.exception.ValidationException {@code RECON_UPLOAD_FAILED} for
   *     a missing column, an unreadable row or a statement id repeated within the file
   * @throws com.jblink.ledger.common.exception.InternalErrorException {@code
   *     RECON_UPLOAD_PROCESSING_FAILED} when storing fails unexpectedly
   */
  UploadResult upload(String source, InputStream content, @Nullable String filename);
}
