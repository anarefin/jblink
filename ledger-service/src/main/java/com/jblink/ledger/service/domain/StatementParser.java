package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.model.ExternalRecord;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;

/**
 * Streams an external statement (08 §5.1) into {@link ExternalRecord}s, a port of Jblink {@code
 * internal/files/files.go} ({@code ProcessCSV}, {@code ProcessJSON}, {@code DetectFileType}).
 *
 * <ul>
 *   <li><b>Format:</b> a {@code .csv} or {@code .json} file name decides; otherwise a body whose
 *       first non-blank character is {@code [} or <code>{</code> is JSON and anything else CSV.
 *   <li><b>CSV</b> (RFC 4180, comma, UTF-8, optional BOM): the header must name {@code amount,
 *       currency, reference, description, date}, in any order and case; {@code id} is optional and
 *       other columns are ignored. Blank lines are skipped.
 *   <li><b>JSON:</b> one array of objects with the same keys; {@code amount} and {@code date} are
 *       required there, the text keys default to {@code ""}.
 *   <li><b>Values:</b> {@code amount} is an exact decimal with at most 18 decimal places and 30
 *       integer digits (never a {@code double}, AM-6); {@code date} is RFC 3339 or a plain {@code
 *       yyyy-MM-dd} (midnight UTC).
 * </ul>
 *
 * A CSV field may hold at most {@value #MAX_FIELD_CHARS} characters and a record at most {@value
 * #MAX_FIELDS} fields, and a JSON string at most {@value #MAX_FIELD_CHARS} characters, so one
 * record never holds more than a bounded amount of memory.
 *
 * <p>Unlike Jblink, which stores 0 or the zero time for a value it cannot read, any unreadable row
 * fails the whole statement with {@code RECON_UPLOAD_FAILED}; the message names the row, never its
 * values.
 */
public final class StatementParser {

  static final List<String> REQUIRED_COLUMNS =
      List.of("amount", "currency", "reference", "description", "date");

  private static final int SNIFF_LIMIT = 1 << 16;

  /** A statement amount has at most this many decimal places (uploads and instant runs). */
  public static final int AMOUNT_MAX_SCALE = 18;

  /** A statement amount has at most this many whole digits. */
  public static final int AMOUNT_MAX_INTEGER_DIGITS = 30;

  private static final char BOM = '﻿';

  /** The longest CSV field or JSON string accepted, in characters. */
  static final int MAX_FIELD_CHARS = 64 * 1024;

  /** The most fields one CSV record (the header included) may have. */
  static final int MAX_FIELDS = 1024;

  private static final JsonFactory JSON =
      JsonFactory.builder()
          .streamReadConstraints(
              StreamReadConstraints.builder()
                  .maxStringLength(MAX_FIELD_CHARS)
                  .maxNameLength(MAX_FIELD_CHARS)
                  .build())
          .build();

  private StatementParser() {}

  /**
   * Parses {@code content} and hands every record to {@code sink}, in file order.
   *
   * @param filename the uploaded or downloaded file name, used only for its extension
   * @return the number of records
   * @throws ValidationException {@code RECON_UPLOAD_FAILED} when the file or a row is unreadable
   */
  public static long parse(
      InputStream content, @Nullable String filename, Consumer<ExternalRecord> sink) {
    BufferedReader reader =
        new BufferedReader(new InputStreamReader(content, StandardCharsets.UTF_8));
    try {
      int first = firstNonBlank(reader);
      if (first < 0) {
        throw failed("the file is empty");
      }
      skipBom(reader);
      return isJson(filename, first) ? parseJson(reader, sink) : parseCsv(reader, sink);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static boolean isJson(@Nullable String filename, int first) {
    String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
    if (name.endsWith(".json")) {
      return true;
    }
    if (name.endsWith(".csv")) {
      return false;
    }
    return first == '[' || first == '{';
  }

  /** The first character that is neither blank nor a BOM, or -1 at the end; the reader is reset. */
  private static int firstNonBlank(BufferedReader reader) throws IOException {
    reader.mark(SNIFF_LIMIT);
    try {
      for (int i = 0; i < SNIFF_LIMIT; i++) {
        int c = reader.read();
        if (c < 0) {
          return -1;
        }
        if (c != BOM && !Character.isWhitespace(c)) {
          return c;
        }
      }
      return ' ';
    } finally {
      reader.reset();
    }
  }

  private static void skipBom(BufferedReader reader) throws IOException {
    reader.mark(1);
    if (reader.read() != BOM) {
      reader.reset();
    }
  }

  // --- CSV ---

  private static long parseCsv(Reader reader, Consumer<ExternalRecord> sink) throws IOException {
    CsvReader csv = new CsvReader(reader);
    List<String> header = csv.next(0);
    if (header == null) {
      throw failed("the file is empty");
    }
    Map<String, Integer> columns = new HashMap<>();
    for (int i = 0; i < header.size(); i++) {
      columns.putIfAbsent(header.get(i).strip().toLowerCase(Locale.ROOT), i);
    }
    int[] at = new int[REQUIRED_COLUMNS.size()];
    for (int i = 0; i < at.length; i++) {
      Integer index = columns.get(REQUIRED_COLUMNS.get(i));
      if (index == null) {
        throw failed("required column '" + REQUIRED_COLUMNS.get(i) + "' not found in CSV");
      }
      at[i] = index;
    }
    Integer idColumn = columns.get("id");
    long row = 0;
    List<String> fields;
    while ((fields = csv.next(row + 1)) != null) {
      if (fields.size() == 1 && fields.getFirst().isEmpty()) {
        continue;
      }
      row++;
      String where = "row " + row;
      if (fields.size() != header.size()) {
        throw failed(where + ": incorrect number of fields");
      }
      String id = idColumn == null ? null : blankToNull(fields.get(idColumn));
      sink.accept(
          new ExternalRecord(
              id,
              amount(fields.get(at[0]), where),
              fields.get(at[1]),
              fields.get(at[2]),
              fields.get(at[3]),
              date(fields.get(at[4]), where)));
    }
    return row;
  }

  /** An RFC 4180 record reader that never holds more than one record. */
  private static final class CsvReader {

    private final Reader in;
    private boolean eof;

    CsvReader(Reader in) {
      this.in = in;
    }

    @Nullable List<String> next(long row) throws IOException {
      if (eof) {
        return null;
      }
      String where = row == 0 ? "header" : "row " + row;
      List<String> fields = new ArrayList<>();
      StringBuilder field = new StringBuilder();
      boolean quoted = false;
      boolean any = false;
      while (true) {
        int c = in.read();
        if (c < 0) {
          eof = true;
          if (quoted) {
            throw failed(where + ": unterminated quoted field");
          }
          if (!any && fields.isEmpty() && field.isEmpty()) {
            return null;
          }
          add(fields, field, where);
          return fields;
        }
        any = true;
        if (quoted) {
          if (c == '"') {
            in.mark(1);
            int n = in.read();
            if (n == '"') {
              append(field, '"', where);
            } else {
              quoted = false;
              if (n >= 0) {
                in.reset();
              }
            }
          } else {
            append(field, (char) c, where);
          }
          continue;
        }
        switch (c) {
          case '"' -> {
            if (field.isEmpty()) {
              quoted = true;
            } else {
              append(field, '"', where);
            }
          }
          case ',' -> {
            add(fields, field, where);
            field.setLength(0);
          }
          case '\r' -> {
            in.mark(1);
            if (in.read() != '\n') {
              in.reset();
            }
            add(fields, field, where);
            return fields;
          }
          case '\n' -> {
            add(fields, field, where);
            return fields;
          }
          default -> append(field, (char) c, where);
        }
      }
    }

    private static void append(StringBuilder field, char c, String where) {
      if (field.length() >= MAX_FIELD_CHARS) {
        throw failed(where + ": a field is longer than " + MAX_FIELD_CHARS + " characters");
      }
      field.append(c);
    }

    private static void add(List<String> fields, StringBuilder field, String where) {
      if (fields.size() >= MAX_FIELDS) {
        throw failed(where + ": more than " + MAX_FIELDS + " fields");
      }
      fields.add(field.toString());
    }
  }

  // --- JSON ---

  private static long parseJson(Reader reader, Consumer<ExternalRecord> sink) {
    try (JsonParser p = JSON.createParser(ObjectReadContext.empty(), reader)) {
      if (p.nextToken() != JsonToken.START_ARRAY) {
        throw failed("expected a JSON array of transactions");
      }
      long record = 0;
      JsonToken token;
      while ((token = p.nextToken()) != JsonToken.END_ARRAY) {
        if (token == null) {
          throw failed("the file is not valid JSON");
        }
        record++;
        String where = "record " + record;
        if (token != JsonToken.START_OBJECT) {
          throw failed(where + ": expected an object");
        }
        sink.accept(record(p, where));
      }
      if (p.nextToken() != null) {
        throw failed("the file is not valid JSON");
      }
      return record;
    } catch (JacksonException e) {
      throw failed("the file is not valid JSON");
    }
  }

  private static ExternalRecord record(JsonParser p, String where) {
    Map<String, @Nullable String> values = new HashMap<>();
    while (p.nextToken() == JsonToken.PROPERTY_NAME) {
      String key = p.currentName().toLowerCase(Locale.ROOT);
      switch (p.nextToken()) {
        case VALUE_STRING, VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> values.put(key, p.getString());
        case START_OBJECT, START_ARRAY -> {
          p.skipChildren();
          values.put(key, null);
        }
        case null, default -> values.put(key, null);
      }
    }
    String amount = values.get("amount");
    String date = values.get("date");
    return new ExternalRecord(
        blankToNull(values.get("id")),
        amount(amount == null ? "" : amount, where),
        orEmpty(values.get("currency")),
        orEmpty(values.get("reference")),
        orEmpty(values.get("description")),
        date(date == null ? "" : date, where));
  }

  // --- values ---

  private static BigDecimal amount(String text, String where) {
    BigDecimal amount;
    try {
      amount = new BigDecimal(text.strip());
    } catch (NumberFormatException e) {
      throw failed(where + ": invalid amount");
    }
    if (!isAmount(amount)) {
      throw failed(where + ": invalid amount");
    }
    return amount;
  }

  /**
   * Whether {@code amount} is a usable statement amount ({@link #AMOUNT_MAX_SCALE} decimals, {@link
   * #AMOUNT_MAX_INTEGER_DIGITS} whole digits), by {@link Money#isBounded(BigDecimal, int, int)}.
   */
  public static boolean isAmount(BigDecimal amount) {
    return Money.isBounded(amount, AMOUNT_MAX_SCALE, AMOUNT_MAX_INTEGER_DIGITS);
  }

  private static Instant date(String text, String where) {
    String value = text.strip();
    try {
      return OffsetDateTime.parse(value).toInstant();
    } catch (DateTimeParseException e) {
      try {
        return LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant();
      } catch (DateTimeParseException e2) {
        throw failed(where + ": invalid date");
      }
    }
  }

  private static @Nullable String blankToNull(@Nullable String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }

  private static String orEmpty(@Nullable String s) {
    return s == null ? "" : s;
  }

  private static ValidationException failed(String message) {
    return new ValidationException(ErrorCode.RECON_UPLOAD_FAILED, message);
  }
}
