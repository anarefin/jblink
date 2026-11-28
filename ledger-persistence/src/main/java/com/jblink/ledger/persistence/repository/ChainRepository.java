package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * The bound tenant's hash chain (03 §13, 02 §2.10; Jblink {@code database/chain.go}), native SQL
 * under RLS: the {@code chain_state} bookmark and the {@code chain_*} columns of {@code
 * transactions}. Amounts are read as PostgreSQL's {@code NUMERIC::text} and {@code created_at} as
 * exact epoch microseconds, so the hash input is the database's own rendering.
 */
@Repository
public class ChainRepository {

  /** The single chain of a tenant (02 §2.10 {@code chain_key DEFAULT 'global'}). */
  public static final String CHAIN_KEY = "global";

  private static final String MICROS = "CAST(floor(extract(epoch FROM %s) * 1000000) AS bigint)";

  private static final String FIELDS =
      "transaction_id, source, destination, CAST(amount AS text), CAST(precise_amount AS text),"
          + " currency, status, reference, "
          + MICROS.formatted("created_at");

  static final String LOCK_STATE =
      "SELECT last_seq, head_hash, genesis_hash, "
          + MICROS.formatted("updated_at")
          + " FROM ledger.chain_state WHERE chain_key = :key";

  static final String ENSURE_STATE =
      "INSERT INTO ledger.chain_state (tenant_id, chain_key) VALUES (:tenant, :key)"
          + " ON CONFLICT DO NOTHING";

  static final String UNSEALED =
      "SELECT id, "
          + FIELDS
          + " FROM ledger.transactions WHERE chain_seq IS NULL AND created_at < :cutoff"
          + " ORDER BY id LIMIT :limit";

  /** Writes only the chain columns, which the immutability trigger allows (02 §2.7). */
  static final String SEAL =
      """
      UPDATE ledger.transactions t
      SET chain_seq = v.seq, chain_prev_hash = v.prev, chain_hash = v.hash
      FROM unnest(CAST(string_to_array(:ids, ',') AS bigint[]),
                  CAST(string_to_array(:seqs, ',') AS bigint[]),
                  string_to_array(:prevs, ','),
                  string_to_array(:hashes, ',')) AS v(id, seq, prev, hash)
      WHERE t.id = v.id AND t.chain_seq IS NULL
      """;

  static final String ADVANCE =
      "UPDATE ledger.chain_state SET last_seq = :seq, head_hash = :head, updated_at = now()"
          + " WHERE chain_key = :key";

  static final String SEALED_AFTER =
      "SELECT chain_seq, chain_prev_hash, chain_hash, "
          + FIELDS
          + " FROM ledger.transactions WHERE chain_seq > :after ORDER BY chain_seq LIMIT :limit";

  static final String BACKLOG =
      "SELECT count(*) FROM ledger.transactions WHERE chain_seq IS NULL AND created_at < :cutoff";

  /** A tenant's chain bookmark. */
  public record State(long lastSeq, String headHash, String genesisHash, Instant updatedAt) {}

  /** The sealed (immutable) columns of one row. */
  public record Fields(
      String transactionId,
      @Nullable String source,
      @Nullable String destination,
      String amount,
      String preciseAmount,
      String currency,
      String status,
      String reference,
      Instant createdAt) {}

  /** A row waiting to be sealed; {@code id} is its apply sequence. */
  public record Unsealed(long id, Fields fields) {}

  /** A sealed row with its stored chain columns. */
  public record Sealed(long seq, String prevHash, String hash, Fields fields) {}

  /** One link to write. */
  public record Link(long id, long seq, String prevHash, String hash) {}

  private final EntityManager entityManager;

  public ChainRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** The bound tenant's chain state, locked {@code FOR UPDATE} until the transaction ends. */
  public Optional<State> lockState() {
    return state(LOCK_STATE + " FOR UPDATE");
  }

  /** The bound tenant's chain state, unlocked. */
  public Optional<State> state() {
    return state(LOCK_STATE);
  }

  /** Creates the tenant's genesis row unless it exists. */
  public void ensureState(String tenantId) {
    entityManager
        .createNativeQuery(ENSURE_STATE)
        .setParameter("tenant", tenantId)
        .setParameter("key", CHAIN_KEY)
        .executeUpdate();
  }

  /** Up to {@code limit} unsealed rows created before {@code cutoff}, in {@code id} order. */
  public List<Unsealed> unsealed(Instant cutoff, int limit) {
    return rows(
            entityManager
                .createNativeQuery(UNSEALED)
                .setParameter("cutoff", Timestamp.from(cutoff))
                .setParameter("limit", limit)
                .getResultList())
        .stream()
        .map(r -> new Unsealed(((Number) r[0]).longValue(), fields(r, 1)))
        .toList();
  }

  /**
   * Writes the links in one statement.
   *
   * @return the rows written
   */
  public int seal(List<Link> links) {
    if (links.isEmpty()) {
      return 0;
    }
    return entityManager
        .createNativeQuery(SEAL)
        .setParameter("ids", join(links, l -> String.valueOf(l.id())))
        .setParameter("seqs", join(links, l -> String.valueOf(l.seq())))
        .setParameter("prevs", join(links, Link::prevHash))
        .setParameter("hashes", join(links, Link::hash))
        .executeUpdate();
  }

  /** Moves the bound tenant's chain state to {@code lastSeq} / {@code headHash}. */
  public void advance(long lastSeq, String headHash) {
    entityManager
        .createNativeQuery(ADVANCE)
        .setParameter("seq", lastSeq)
        .setParameter("head", headHash)
        .setParameter("key", CHAIN_KEY)
        .executeUpdate();
  }

  /** Up to {@code limit} sealed rows with {@code chain_seq > afterSeq}, in chain order. */
  public List<Sealed> sealedAfter(long afterSeq, int limit) {
    return rows(
            entityManager
                .createNativeQuery(SEALED_AFTER)
                .setParameter("after", afterSeq)
                .setParameter("limit", limit)
                .getResultList())
        .stream()
        .map(r -> new Sealed(((Number) r[0]).longValue(), text(r[1]), text(r[2]), fields(r, 3)))
        .toList();
  }

  /** Unsealed rows created before {@code cutoff}. */
  public long backlog(Instant cutoff) {
    return ((Number)
            entityManager
                .createNativeQuery(BACKLOG)
                .setParameter("cutoff", Timestamp.from(cutoff))
                .getSingleResult())
        .longValue();
  }

  private Optional<State> state(String sql) {
    return rows(entityManager.createNativeQuery(sql).setParameter("key", CHAIN_KEY).getResultList())
        .stream()
        .findFirst()
        .map(r -> new State(((Number) r[0]).longValue(), text(r[1]), text(r[2]), micros(r[3])));
  }

  private static Fields fields(Object[] r, int at) {
    return new Fields(
        text(r[at]),
        (String) r[at + 1],
        (String) r[at + 2],
        text(r[at + 3]),
        text(r[at + 4]),
        text(r[at + 5]),
        text(r[at + 6]),
        text(r[at + 7]),
        micros(r[at + 8]));
  }

  private static Instant micros(Object value) {
    return Instant.EPOCH.plus(((Number) value).longValue(), ChronoUnit.MICROS);
  }

  private static String text(@Nullable Object value) {
    return value == null ? "" : value.toString();
  }

  @SuppressWarnings("unchecked")
  private static List<Object[]> rows(List<?> result) {
    return (List<Object[]>) result;
  }

  private static String join(List<Link> links, java.util.function.Function<Link, String> part) {
    return links.stream().map(part).collect(Collectors.joining(","));
  }
}
