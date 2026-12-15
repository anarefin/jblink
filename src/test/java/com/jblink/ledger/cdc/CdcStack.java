package com.jblink.ledger.cdc;

import com.github.dockerjava.api.DockerClient;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.MountableFile;

/**
 * The {@code docker compose --profile cdc} stack in Testcontainers (jledger 13, D-113.1): a
 * PostgreSQL started with {@code wal_level=logical} and provisioned by the real {@code
 * ops/postgres/init} scripts, a single-node KRaft Kafka, and Debezium Server running the real
 * {@code ops/debezium/application.properties} (Outbox Event Router on {@code
 * ledger.ledger_events}).
 *
 * <p>Network aliases and credentials are the compose ones, so the Debezium configuration is used as
 * shipped. Kafka's host port is fixed per run so a killed broker comes back on the same address.
 */
final class CdcStack implements AutoCloseable {

  static final String TOPIC = "jblink.events";
  static final String OWNER_PASSWORD = "owner-cdc-secret";
  static final String CDC_PASSWORD = "jblink_cdc_dev";

  private static final Path OPS = locateOps();

  final Network network = Network.newNetwork();
  final int kafkaHostPort = freePort();

  @SuppressWarnings("resource")
  final GenericContainer<?> postgres =
      new GenericContainer<>("postgres:18")
          .withNetwork(network)
          .withNetworkAliases("postgres")
          .withEnv(
              Map.of(
                  "POSTGRES_DB",
                  LedgerContainers.DATABASE,
                  "POSTGRES_USER",
                  "postgres",
                  "POSTGRES_PASSWORD",
                  "postgres",
                  "LEDGER_OWNER_PASSWORD",
                  OWNER_PASSWORD,
                  "JBLINK_CDC_PASSWORD",
                  CDC_PASSWORD))
          // As the compose postgres service.
          .withCommand(
              "postgres",
              "-c",
              "wal_level=logical",
              "-c",
              "max_connections=200",
              "-c",
              "track_commit_timestamp=on")
          .withCopyFileToContainer(
              MountableFile.forHostPath(OPS.resolve("postgres/init")),
              "/docker-entrypoint-initdb.d")
          .withExposedPorts(5432)
          .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2))
          .withStartupTimeout(Duration.ofMinutes(2));

  @SuppressWarnings("resource")
  final GenericContainer<?> kafka =
      new GenericContainer<>(KafkaImage.NAME)
          .withNetwork(network)
          .withNetworkAliases("kafka")
          .withEnv(KafkaImage.env("localhost:" + kafkaHostPort))
          .withExposedPorts(29092)
          .waitingFor(Wait.forLogMessage(".*Kafka Server started.*", 1))
          .withStartupTimeout(Duration.ofMinutes(2));

  @SuppressWarnings("resource")
  final GenericContainer<?> debezium =
      new GenericContainer<>(DebeziumImage.NAME)
          .withNetwork(network)
          .withNetworkAliases("debezium")
          .withEnv("DEBEZIUM_SOURCE_DATABASE_PASSWORD", CDC_PASSWORD)
          .withCopyFileToContainer(
              MountableFile.forHostPath(OPS.resolve("debezium/application.properties")),
              "/debezium/config/application.properties")
          .withExposedPorts(8080)
          .waitingFor(Wait.forHttp("/q/health/ready").forPort(8080))
          .withStartupTimeout(Duration.ofMinutes(3));

  CdcStack() {
    kafka.setPortBindings(List.of(kafkaHostPort + ":29092"));
  }

  /** Starts PostgreSQL and Kafka and migrates; Debezium is started by {@link #startDebezium()}. */
  void startDatabaseAndKafka() {
    LedgerContainers.startAndMigrate(); // the shared Redis
    Startables.deepStart(Stream.of(postgres, kafka)).join();
    Flyway.configure()
        .dataSource(jdbcUrl(), LedgerContainers.OWNER_USER, OWNER_PASSWORD)
        .schemas("ledger")
        .defaultSchema("ledger")
        .createSchemas(true)
        .locations("classpath:db/migration")
        .placeholders(LedgerContainers.flywayPlaceholders())
        .outOfOrder(true)
        .load()
        .migrate();
  }

  void startDebezium() {
    debezium.start();
  }

  String jdbcUrl() {
    return "jdbc:postgresql://%s:%d/%s"
        .formatted(postgres.getHost(), postgres.getMappedPort(5432), LedgerContainers.DATABASE);
  }

  String bootstrapServers() {
    return "localhost:" + kafkaHostPort;
  }

  /** SIGKILLs a container; its filesystem (Kafka log, Debezium offsets) is kept. */
  static void kill(GenericContainer<?> c) {
    docker().killContainerCmd(c.getContainerId()).exec();
  }

  /** Starts a killed (or exited) container again, unless it is already running. */
  static void restart(GenericContainer<?> c) {
    DockerClient d = docker();
    Boolean running = d.inspectContainerCmd(c.getContainerId()).exec().getState().getRunning();
    if (!Boolean.TRUE.equals(running)) {
      d.startContainerCmd(c.getContainerId()).exec();
    }
  }

  static boolean running(GenericContainer<?> c) {
    return Boolean.TRUE.equals(
        docker().inspectContainerCmd(c.getContainerId()).exec().getState().getRunning());
  }

  @Override
  public void close() {
    debezium.stop();
    kafka.stop();
    postgres.stop();
    network.close();
  }

  private static DockerClient docker() {
    return DockerClientFactory.instance().client();
  }

  private static int freePort() {
    try (ServerSocket s = new ServerSocket(0)) {
      return s.getLocalPort();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Path locateOps() {
    for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
      if (Files.isDirectory(p.resolve("ops/debezium"))) {
        return p.resolve("ops");
      }
    }
    throw new IllegalStateException("ops/debezium not found above the working directory");
  }

  /** The compose {@code kafka} service: apache/kafka in KRaft mode, one node. */
  static final class KafkaImage {
    static final String NAME = "apache/kafka:4.4.0";

    static Map<String, String> env(String externalAddress) {
      return Map.ofEntries(
          Map.entry("KAFKA_NODE_ID", "1"),
          Map.entry("KAFKA_PROCESS_ROLES", "broker,controller"),
          Map.entry("KAFKA_LISTENERS", "PLAINTEXT://:9092,CONTROLLER://:9093,EXTERNAL://:29092"),
          Map.entry(
              "KAFKA_ADVERTISED_LISTENERS", "PLAINTEXT://kafka:9092,EXTERNAL://" + externalAddress),
          Map.entry(
              "KAFKA_LISTENER_SECURITY_PROTOCOL_MAP",
              "PLAINTEXT:PLAINTEXT,CONTROLLER:PLAINTEXT,EXTERNAL:PLAINTEXT"),
          Map.entry("KAFKA_CONTROLLER_QUORUM_VOTERS", "1@kafka:9093"),
          Map.entry("KAFKA_CONTROLLER_LISTENER_NAMES", "CONTROLLER"),
          Map.entry("KAFKA_INTER_BROKER_LISTENER_NAME", "PLAINTEXT"),
          Map.entry("KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR", "1"),
          Map.entry("KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR", "1"),
          Map.entry("KAFKA_TRANSACTION_STATE_LOG_MIN_ISR", "1"),
          Map.entry("KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS", "0"),
          Map.entry("KAFKA_NUM_PARTITIONS", "3"));
    }

    private KafkaImage() {}
  }

  static final class DebeziumImage {
    static final String NAME = "quay.io/debezium/server:3.7.1.Final";

    private DebeziumImage() {}
  }
}
