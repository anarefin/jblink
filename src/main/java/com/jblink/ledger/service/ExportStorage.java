package com.jblink.ledger.service;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Where CSV exports go (jledger 17): an object store such as MinIO/S3, implemented in the
 * integration package. Each object is streamed, so an export holds at most one upload part in
 * memory whatever its size.
 */
public interface ExportStorage {

  /** The bucket the keys live in. */
  String bucket();

  /** Starts a streamed upload of {@code key}. */
  Upload open(String key);

  /** One streamed upload: write to {@link #out()}, then {@link #complete()} or {@link #abort()}. */
  interface Upload {

    /** The object's bytes go here. */
    OutputStream out();

    /** Finishes the object; only then is it visible. */
    void complete() throws IOException;

    /** Drops what was uploaded; never throws. */
    void abort();
  }
}
