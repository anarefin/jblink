package com.jblink.ledger.queue.scheduler;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.client.protocol.ScoredEntry;
import tools.jackson.databind.json.JsonMapper;

/**
 * A Redis ZSET of delayed stream entries scored by due time in epoch-ms (04 §5; ADR 0001), {@code
 * ledger:q:delayed} for scheduled transactions. Generic: each member names its own target stream
 * and carries the flat fields that stream entry gets, so other delayed actions (inflight
 * auto-commit and auto-expiry, ticket 21) share the ZSET and its mover.
 *
 * <p>A member is the JSON {@code {"t": target, "f": {fields, sorted by key}}}, so scheduling the
 * same entry twice (a redelivered outbox event) keeps one member. {@link #moveDue} moves due
 * members in one Lua script: each is removed and added to its stream in the same atomic step, so
 * however many movers run, a member reaches its stream once. A member that cannot be decoded or
 * added is set aside on the list {@code <key>:malformed} rather than blocking the others.
 *
 * <p>The script touches the target streams without declaring them as keys, which a standalone or
 * sentinel Redis allows; a Redis Cluster deployment would need the targets in one hash slot.
 */
public class DelayedQueue {

  /** The ZSET of scheduled transactions (ruling 9: a global key, no tenant). */
  public static final String KEY = "ledger:q:delayed";

  public static final String MALFORMED_SUFFIX = ":malformed";

  static final String TARGET = "t";
  static final String FIELDS = "f";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String MOVE_DUE =
      """
      local due = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, \
      tonumber(ARGV[2]))
      local moved = 0
      local malformed = 0
      for _, member in ipairs(due) do
        redis.call('ZREM', KEYS[1], member)
        local ok, entry = pcall(cjson.decode, member)
        local args = nil
        if ok and type(entry) == 'table' and type(entry.t) == 'string' \
      and type(entry.f) == 'table' then
          args = {}
          for k, v in pairs(entry.f) do
            if type(v) ~= 'string' then
              args = nil
              break
            end
            args[#args + 1] = k
            args[#args + 1] = v
          end
          if args ~= nil and #args == 0 then
            args = nil
          end
        end
        local added = false
        if args ~= nil then
          local id = redis.pcall('XADD', entry.t, '*', unpack(args))
          added = type(id) == 'string'
        end
        if added then
          moved = moved + 1
        else
          redis.call('RPUSH', KEYS[2], member)
          malformed = malformed + 1
        end
      end
      return {moved, malformed}
      """;

  /**
   * One {@link #moveDue} call.
   *
   * @param moved entries added to their target streams
   * @param malformed entries set aside on {@code <key>:malformed}
   */
  public record Moved(int moved, int malformed) {
    public int total() {
      return moved + malformed;
    }
  }

  private final RedissonClient redisson;
  private final String key;

  public DelayedQueue(RedissonClient redisson, String key) {
    this.redisson = redisson;
    this.key = key;
  }

  public String key() {
    return key;
  }

  /** Schedules {@code fields} as an entry of {@code targetStream} once {@code dueAt} is reached. */
  public void schedule(String targetStream, Map<String, String> fields, Instant dueAt) {
    if (fields.isEmpty()) {
      throw new IllegalArgumentException("a delayed entry needs at least one field");
    }
    // Epoch-ms stay below 2^53, so the double score is exact.
    set().add((double) dueAt.toEpochMilli(), member(targetStream, fields));
  }

  /** Moves up to {@code limit} entries due at {@code now}, oldest first, in one atomic script. */
  public Moved moveDue(Instant now, int limit) {
    List<Object> result =
        redisson
            .getScript(StringCodec.INSTANCE)
            .eval(
                RScript.Mode.READ_WRITE,
                MOVE_DUE,
                RScript.ReturnType.LIST,
                List.<Object>of(key, key + MALFORMED_SUFFIX),
                Long.toString(now.toEpochMilli()),
                Integer.toString(limit));
    return new Moved(toInt(result.get(0)), toInt(result.get(1)));
  }

  /** Entries waiting, due or not. */
  public long size() {
    return set().size();
  }

  /** The due time of the earliest entry, if any. */
  public Optional<Instant> earliestDue() {
    Collection<ScoredEntry<String>> first = set().entryRange(0, 0);
    return first.stream().findFirst().map(e -> Instant.ofEpochMilli(e.getScore().longValue()));
  }

  static String member(String targetStream, Map<String, String> fields) {
    Map<String, Object> member = new LinkedHashMap<>();
    member.put(TARGET, targetStream);
    member.put(FIELDS, new TreeMap<>(fields));
    return JSON.writeValueAsString(member);
  }

  private RScoredSortedSet<String> set() {
    return redisson.getScoredSortedSet(key, StringCodec.INSTANCE);
  }

  private static int toInt(Object value) {
    return ((Number) value).intValue();
  }
}
