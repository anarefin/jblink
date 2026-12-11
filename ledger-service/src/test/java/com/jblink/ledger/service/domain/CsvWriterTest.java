package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Jledger 17: the export CSV is RFC 4180 and safe to open in a spreadsheet. */
class CsvWriterTest {

  @Test
  void fieldsAreQuotedOnlyWhenNeeded() {
    assertThat(csv(new String[] {"txn_1", "a,b", "say \"hi\"", "", "line\nbreak", "-500"}))
        .isEqualTo("txn_1,\"a,b\",\"say \"\"hi\"\"\",,\"line\nbreak\",-500\r\n");
  }

  @Test
  void aFormulaIsDefused() {
    assertThat(csv(new String[] {"=SUM(A1)", "@World", "+1+1", "-1.5"}))
        .isEqualTo("\"'=SUM(A1)\",\"'@World\",\"'+1+1\",-1.5\r\n");
  }

  @Test
  void theHeaderIsARow() {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    CsvWriter writer = new CsvWriter(bytes);
    writer.header(List.of("a", "b"));
    writer.flush();
    assertThat(bytes.toString(StandardCharsets.UTF_8)).isEqualTo("a,b\r\n");
  }

  private static String csv(String[] row) {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    CsvWriter writer = new CsvWriter(bytes);
    writer.row(row);
    writer.flush();
    return bytes.toString(StandardCharsets.UTF_8);
  }
}
