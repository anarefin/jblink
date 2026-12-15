package com.jblink.ledger.integration.reconciliation;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.service.ReconciliationUploadService;
import com.jblink.ledger.service.model.UploadResult;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;

/**
 * {@code POST /reconciliation/upload} with {@code {url, source}} (08 §5.1): fetches the statement
 * through the SSRF-guarded {@link StatementDownloader}, then stores it exactly like a file upload.
 * The download finishes before the database transaction starts, so a slow server never holds a
 * connection.
 */
public class ReconciliationUrlUploads {

  private final StatementDownloader downloader;
  private final ReconciliationUploadService uploads;

  public ReconciliationUrlUploads(
      StatementDownloader downloader, ReconciliationUploadService uploads) {
    this.downloader = downloader;
    this.uploads = uploads;
  }

  /**
   * Fetches {@code url} and stores it under a new upload.
   *
   * @throws com.jblink.ledger.common.exception.LedgerException as {@link
   *     StatementDownloader#download} and {@link ReconciliationUploadService#upload} do
   */
  public UploadResult upload(String url, String source) {
    try (StatementDownloader.Download download = downloader.download(url);
        InputStream in = Files.newInputStream(download.file())) {
      return uploads.upload(source, in, download.filename());
    } catch (IOException e) {
      throw new InternalErrorException(
          ErrorCode.RECON_UPLOAD_PROCESSING_FAILED, StatementDownloader.PROCESSING_FAILED, null, e);
    }
  }
}
