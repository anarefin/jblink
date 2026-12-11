package com.jblink.ledger.service.domain;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * RFC 4180 CSV, UTF-8, CRLF line ends (jledger 17 exports). A field with a comma, quote, CR or LF
 * is quoted, its quotes doubled. A field starting with {@code = + - @}, tab or CR is prefixed with
 * a quote character ({@code '}) inside the quotes, so a spreadsheet never runs it as a formula,
 * except a plain number such as {@code -500}.
 */
public final class CsvWriter {

  private final Writer out;

  public CsvWriter(OutputStream out) {
    this.out = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), 64 * 1024);
  }

  public void header(List<String> columns) {
    row(columns.toArray(String[]::new));
  }

  public void row(String[] fields) {
    try {
      for (int i = 0; i < fields.length; i++) {
        if (i > 0) {
          out.write(',');
        }
        out.write(escape(fields[i]));
      }
      out.write("\r\n");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Writes out what is buffered; the underlying stream stays open. */
  public void flush() {
    try {
      out.flush();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static String escape(String field) {
    String value = field;
    boolean formula =
        !value.isEmpty()
            && "=+-@\t\r".indexOf(value.charAt(0)) >= 0
            && !value.matches("-?[0-9]+(\\.[0-9]+)?");
    if (formula) {
      value = "'" + value;
    }
    if (formula
        || value.contains(",")
        || value.contains("\"")
        || value.contains("\n")
        || value.contains("\r")) {
      return "\"" + value.replace("\"", "\"\"") + "\"";
    }
    return value;
  }
}
