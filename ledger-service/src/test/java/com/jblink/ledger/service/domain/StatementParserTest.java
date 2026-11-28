package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.model.ExternalRecord;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * External statement parsing (08 §5.1), after Jblink {@code internal/files/files.go}: CSV with the
 * columns {@code amount, currency, reference, description, date}, or a JSON array of the same
 * objects. Unlike Jblink, an unparseable amount or date fails the upload instead of becoming 0.
 */
class StatementParserTest {

  @Test
  void aCsvStatementYieldsOneRecordPerRowWithExactAmounts() {
    List<ExternalRecord> rows =
        parse(
            "data.csv",
            "ID,Amount,Currency,Reference,Description,Date\n"
                + "ext_1,100.50,USD,ref_1,test row,2024-01-01T10:00:00Z\n"
                + "ext_2,200.00,USD,ref_2,\"row, with comma\",2024-01-02T10:00:00+01:00\n");

    assertThat(rows)
        .containsExactly(
            new ExternalRecord(
                "ext_1",
                new BigDecimal("100.50"),
                "USD",
                "ref_1",
                "test row",
                Instant.parse("2024-01-01T10:00:00Z")),
            new ExternalRecord(
                "ext_2",
                new BigDecimal("200.00"),
                "USD",
                "ref_2",
                "row, with comma",
                Instant.parse("2024-01-02T09:00:00Z")));
  }

  @Test
  void csvHeadersAreCaseAndOrderInsensitiveTheIdIsOptionalAndExtraColumnsAreIgnored() {
    List<ExternalRecord> rows =
        parse(
            null,
            "﻿ date , REFERENCE,amount,currency,description,extra\r\n"
                + "2024-01-03,r,-5,EUR,\"say \"\"hi\"\"\nthere\",x\r\n"
                + "\r\n");

    assertThat(rows)
        .containsExactly(
            new ExternalRecord(
                null,
                new BigDecimal("-5"),
                "EUR",
                "r",
                "say \"hi\"\nthere",
                Instant.parse("2024-01-03T00:00:00Z")));
  }

  @Test
  void aCsvWithoutARequiredColumnIsRefused() {
    assertFails("data.csv", "Foo,Bar\n1,2\n", "required column 'amount' not found in CSV");
    assertFails(
        "data.csv",
        "amount,currency,reference,date\n1,USD,r,2024-01-01\n",
        "required column 'description' not found in CSV");
  }

  @Test
  void anEmptyFileIsRefused() {
    assertFails("data.csv", "", "the file is empty");
    assertFails(null, "  \n", "the file is empty");
  }

  @Test
  void aHeaderOnlyCsvHasNoRecords() {
    assertThat(parse("d.csv", "amount,currency,reference,description,date\n")).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "abc,USD,r,d,2024-01-01T00:00:00Z|row 1: invalid amount",
        ",USD,r,d,2024-01-01T00:00:00Z|row 1: invalid amount",
        "1e999999999,USD,r,d,2024-01-01T00:00:00Z|row 1: invalid amount",
        "0.0000000000000000001,USD,r,d,2024-01-01T00:00:00Z|row 1: invalid amount",
        "1,USD,r,d,yesterday|row 1: invalid date",
        "1,USD,r,d,|row 1: invalid date",
        "1,USD,r,d|row 1: incorrect number of fields",
        "1,USD,r,d,2024-01-01,x|row 1: incorrect number of fields",
        "1,USD,\"r,d,2024-01-01|row 1: unterminated quoted field",
      })
  void anUnparseableCsvRowIsRefused(String spec) {
    String[] parts = spec.split("\\|");
    assertFails(
        "d.csv", "amount,currency,reference,description,date\n" + parts[0] + "\n", parts[1]);
  }

  // A field or a record cannot grow without bound (a 256 MB quoted field would be held in memory).
  @Test
  void anOversizedFieldIsRefused() {
    String header = "amount,currency,reference,description,date\n";
    String atLimit = "x".repeat(StatementParser.MAX_FIELD_CHARS);
    assertThat(parse("d.csv", header + "1,USD,r," + atLimit + ",2024-01-01\n")).hasSize(1);
    assertFails(
        "d.csv",
        header + "1,USD,r," + atLimit + "y,2024-01-01\n",
        "row 1: a field is longer than 65536 characters");
    assertFails(
        "d.csv",
        header + "1,USD,r,\"" + "q".repeat(StatementParser.MAX_FIELD_CHARS + 1),
        "row 1: a field is longer than 65536 characters");
    assertFails(
        "d.csv",
        "amount,currency,reference,description,date," + "h".repeat(70_000) + "\n",
        "header: a field is longer than 65536 characters");
  }

  @Test
  void aRecordWithTooManyFieldsIsRefused() {
    String manyColumns = ",x".repeat(StatementParser.MAX_FIELDS);
    assertFails(
        "d.csv",
        "amount,currency,reference,description,date" + manyColumns + "\n",
        "header: more than 1024 fields");
    assertFails(
        "d.csv",
        "amount,currency,reference,description,date\n1,USD,r,d,2024-01-01" + manyColumns + "\n",
        "row 1: more than 1024 fields");
  }

  @Test
  void anOversizedJsonStringIsRefused() {
    assertFails(
        "d.json",
        "[{\"amount\": 1, \"date\": \"2024-01-01\", \"description\": \""
            + "x".repeat(StatementParser.MAX_FIELD_CHARS + 1)
            + "\"}]",
        "the file is not valid JSON");
  }

  @Test
  void aJsonArrayStatementYieldsOneRecordPerObject() {
    List<ExternalRecord> rows =
        parse(
            "data.json",
            "[{\"id\": \"ext_9\", \"amount\": 300, \"currency\": \"USD\", \"reference\": \"r9\","
                + " \"description\": \"json row\", \"date\": \"2024-01-03T10:00:00Z\","
                + " \"meta\": {\"x\": [1, 2]}},"
                + " {\"amount\": \"0.1\", \"date\": \"2024-01-04T00:00:00Z\"}]");

    assertThat(rows)
        .containsExactly(
            new ExternalRecord(
                "ext_9",
                new BigDecimal("300"),
                "USD",
                "r9",
                "json row",
                Instant.parse("2024-01-03T10:00:00Z")),
            new ExternalRecord(
                null, new BigDecimal("0.1"), "", "", "", Instant.parse("2024-01-04T00:00:00Z")));
  }

  @Test
  void aJsonFileIsRecognisedByContentWhenTheNameSaysNothing() {
    assertThat(parse("download", "  [{\"amount\": 1.25, \"date\": \"2024-01-04\"}]"))
        .extracting(ExternalRecord::amount)
        .containsExactly(new BigDecimal("1.25"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"amount\": 1}|expected a JSON array of transactions",
        "[{\"amount\": 1, \"date\": \"2024-01-01\"}, 7]|record 2: expected an object",
        "[{\"date\": \"2024-01-01\"}]|record 1: invalid amount",
        "[{\"amount\": true, \"date\": \"2024-01-01\"}]|record 1: invalid amount",
        "[{\"amount\": 1}]|record 1: invalid date",
        "[{\"amount\": 1, \"date\": \"2024-01-01\"}|the file is not valid JSON",
        "[{\"amount\": 1, \"date\": \"2024-01-01\"}] trailing|the file is not valid JSON",
      })
  void anUnparseableJsonStatementIsRefused(String spec) {
    String[] parts = spec.split("\\|");
    assertFails("d.json", parts[0], parts[1]);
  }

  private static List<ExternalRecord> parse(@Nullable String name, String content) {
    List<ExternalRecord> out = new ArrayList<>();
    long count =
        StatementParser.parse(
            new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), name, out::add);
    assertThat(count).isEqualTo(out.size());
    return out;
  }

  private static void assertFails(@Nullable String name, String content, String message) {
    assertThatThrownBy(() -> parse(name, content))
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.RECON_UPLOAD_FAILED);
              assertThat(e.getMessage()).isEqualTo(message);
            });
  }
}
