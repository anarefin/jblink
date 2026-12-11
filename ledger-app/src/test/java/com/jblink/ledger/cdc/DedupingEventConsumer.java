package com.jblink.ledger.cdc;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;

/**
 * A consumer written the way the docs tell product teams to write one (D-113.1): it reads {@code
 * jblink.events}, keeps only its own tenant's records ({@code tenant_id}, the record key, because
 * the CDC role bypasses row-level security), and processes each {@code event_id} once however many
 * times Kafka delivers it.
 */
final class DedupingEventConsumer implements AutoCloseable {

  /** One processed event. */
  record Processed(String eventId, long seq, String type, String value) {}

  private final KafkaConsumer<String, String> consumer;
  private final String tenantId;
  private final Map<String, Processed> processed = new LinkedHashMap<>();
  private int deliveries;
  private int duplicates;
  private int otherTenants;

  DedupingEventConsumer(String bootstrapServers, String tenantId) {
    Properties p = new Properties();
    p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    p.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
    p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
    p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
    p.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, "true");
    this.consumer = new KafkaConsumer<>(p);
    this.tenantId = tenantId;
    consumer.subscribe(List.of(CdcStack.TOPIC));
  }

  /** Polls once; returns how many new events were processed. */
  int poll() {
    int fresh = 0;
    for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
      if (!tenantId.equals(r.key())) {
        otherTenants++;
        continue;
      }
      deliveries++;
      String eventId = header(r, "id");
      if (processed.containsKey(eventId)) {
        duplicates++;
        continue;
      }
      processed.put(
          eventId,
          new Processed(eventId, Long.parseLong(header(r, "seq")), header(r, "type"), r.value()));
      fresh++;
    }
    return fresh;
  }

  Map<String, Processed> processed() {
    return processed;
  }

  List<Long> processedSeqs() {
    List<Long> seqs = new ArrayList<>();
    processed.values().forEach(e -> seqs.add(e.seq()));
    return seqs;
  }

  int deliveries() {
    return deliveries;
  }

  int duplicates() {
    return duplicates;
  }

  int otherTenants() {
    return otherTenants;
  }

  private static String header(ConsumerRecord<String, String> r, String name) {
    Header h = r.headers().lastHeader(name);
    if (h == null) {
      throw new IllegalStateException("record without header " + name + ": " + r);
    }
    return unquote(new String(h.value(), StandardCharsets.UTF_8));
  }

  // Debezium Server writes JSON-formatted header values: strings arrive quoted.
  private static String unquote(String s) {
    return s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")
        ? s.substring(1, s.length() - 1)
        : s;
  }

  @Override
  public void close() {
    consumer.close();
  }
}
