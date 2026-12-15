package com.jblink.ledger.cdc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;

/**
 * What a CDC test leaves behind when an event does not reach its consumer: enough to tell whether
 * PostgreSQL, Debezium, Kafka or the test's own consumer lost it. Written to {@code
 * build/cdc-diagnostics/}; a rerun does not overwrite it.
 */
final class CdcDiagnostics {

  private static final String EVENTS =
      "SELECT seq, event_id, type, xmin, pg_xact_commit_timestamp(xmin) AS committed_at"
          + " FROM ledger.ledger_events ORDER BY seq";
  private static final String SLOTS = "SELECT * FROM pg_replication_slots";

  private CdcDiagnostics() {}

  /** Writes every file it can; a source that cannot be read leaves the reason in its file. */
  static Path write(CdcStack stack, String topic, String debeziumLog) {
    try {
      Path dir = Files.createDirectories(Path.of("build/cdc-diagnostics"));
      dir = Files.createTempDirectory(dir, "run-").toAbsolutePath();
      save(dir, "debezium.log", () -> debeziumLog);
      save(dir, "topic.tsv", () -> topic(stack.bootstrapServers(), topic));
      // Asked in the container too: the dump above also fails if only the host port is broken.
      save(dir, "topic-offsets-in-container.txt", () -> offsetsInContainer(stack, topic));
      save(dir, "kafka.log", stack.kafka::getLogs);
      save(dir, "ledger_events.tsv", () -> query(stack, EVENTS));
      save(dir, "replication_slots.tsv", () -> query(stack, SLOTS));
      return dir;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String offsetsInContainer(CdcStack stack, String topic) throws Exception {
    return stack
        .kafka
        .execInContainer(
            "/opt/kafka/bin/kafka-get-offsets.sh",
            "--bootstrap-server",
            "localhost:9092",
            "--topic",
            topic)
        .toString();
  }

  private static void save(Path dir, String file, Source source) throws IOException {
    String text;
    try {
      text = source.read();
    } catch (Exception e) {
      text = "could not be read: " + e;
    }
    Files.writeString(dir.resolve(file), text);
  }

  /** Every record of the topic, read from offset 0 without a consumer group. */
  private static String topic(String bootstrapServers, String topic) {
    Properties p = new Properties();
    p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
    p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
    StringBuilder out = new StringBuilder("partition\toffset\ttimestamp\tkey\tseq\n");
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p)) {
      List<TopicPartition> partitions =
          consumer.partitionsFor(topic).stream()
              .map(i -> new TopicPartition(i.topic(), i.partition()))
              .toList();
      consumer.assign(partitions);
      consumer.seekToBeginning(partitions);
      var ends = consumer.endOffsets(partitions);
      while (partitions.stream().anyMatch(tp -> consumer.position(tp) < ends.get(tp))) {
        for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
          Header seq = r.headers().lastHeader("seq");
          out.append(r.partition()).append('\t').append(r.offset()).append('\t');
          out.append(r.timestamp()).append('\t').append(r.key()).append('\t');
          out.append(seq == null ? "-" : new String(seq.value(), StandardCharsets.UTF_8));
          out.append('\n');
        }
      }
    }
    return out.toString();
  }

  private static String query(CdcStack stack, String sql) throws Exception {
    StringBuilder out = new StringBuilder();
    try (Connection c = DriverManager.getConnection(stack.jdbcUrl(), "postgres", "postgres");
        Statement s = c.createStatement();
        ResultSet r = s.executeQuery(sql)) {
      int columns = r.getMetaData().getColumnCount();
      for (int i = 1; i <= columns; i++) {
        out.append(r.getMetaData().getColumnLabel(i)).append(i == columns ? '\n' : '\t');
      }
      while (r.next()) {
        for (int i = 1; i <= columns; i++) {
          out.append(r.getString(i)).append(i == columns ? '\n' : '\t');
        }
      }
    }
    return out.toString();
  }

  @FunctionalInterface
  private interface Source {
    String read() throws Exception;
  }
}
