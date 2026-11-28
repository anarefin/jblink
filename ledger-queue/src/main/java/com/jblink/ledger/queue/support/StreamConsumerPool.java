package com.jblink.ledger.queue.support;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.AutoClaimResult;
import org.redisson.api.stream.StreamCreateGroupArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamReadGroupArgs;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * A pool of consumers of one Redis stream in one consumer group, on virtual threads (the webhook,
 * hook and search-index queues). Each consumer loops: create the group if needed, claim entries
 * idle past the visibility timeout ({@code XAUTOCLAIM}, at most once a second), otherwise read new
 * ones ({@code XREADGROUP}, blocking up to the poll timeout), and hand them to {@link #handle}. A
 * failure is logged by kind, the group is recreated after {@code NOGROUP} (Redis lost the stream),
 * and the consumer pauses 500 ms. Subclasses acknowledge what they handled with {@link
 * #acknowledge}.
 */
public abstract class StreamConsumerPool implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(StreamConsumerPool.class);

  /** The shape of one pool. */
  public record Settings(
      String name,
      String group,
      String instanceId,
      int consumers,
      int batchSize,
      Duration visibilityTimeout,
      Duration pollTimeout,
      Duration shutdownTimeout,
      boolean interruptOnStop) {}

  private final RStream<String, String> stream;
  private final Settings settings;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;
  private volatile boolean groupReady;

  protected StreamConsumerPool(RedissonClient redisson, String streamKey, Settings settings) {
    this.stream = redisson.getStream(streamKey, StringCodec.INSTANCE);
    this.settings = settings;
  }

  /** Called once before the consumers start; {@code false} leaves the pool stopped. */
  protected boolean prepare() {
    return true;
  }

  /** Handles a batch of at most {@code batchSize} entries and acknowledges each it is done with. */
  protected abstract void handle(Map<StreamMessageId, Map<String, String>> entries);

  @Override
  public synchronized void start() {
    if (running || !prepare()) {
      return;
    }
    running = true;
    for (int i = 0; i < settings.consumers(); i++) {
      String consumer = settings.instanceId() + "-" + settings.name() + "-" + i;
      threads.add(
          Thread.ofVirtual().name(settings.name() + "-consumer-" + i).start(() -> loop(consumer)));
    }
    log.info("{} worker started with {} consumers", settings.name(), settings.consumers());
  }

  @Override
  public void stop() {
    List<Thread> stopping;
    synchronized (this) {
      running = false;
      stopping = new ArrayList<>(threads);
      threads.clear();
    }
    long deadline = System.nanoTime() + settings.shutdownTimeout().toNanos();
    for (Thread t : stopping) {
      if (settings.interruptOnStop()) {
        t.interrupt();
      }
      long wait = deadline - System.nanoTime();
      if (wait > 0) {
        try {
          t.join(Duration.ofNanos(wait));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return;
        }
      }
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  /** The stream this pool consumes. */
  protected final RStream<String, String> stream() {
    return stream;
  }

  /** Acknowledges and deletes one entry. */
  protected final void acknowledge(StreamMessageId id) {
    stream.ack(settings.group(), id);
    stream.remove(id);
  }

  /** Sleeps; {@code false} when interrupted (the pool is stopping). */
  protected static boolean pause(Duration d) {
    try {
      Thread.sleep(d);
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private void loop(String consumer) {
    long nextClaim = 0;
    while (running) {
      try {
        ensureGroup();
        Map<StreamMessageId, Map<String, String>> entries = Map.of();
        if (System.nanoTime() - nextClaim >= 0) {
          entries = claimIdle(consumer);
          nextClaim = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        }
        if (entries.isEmpty() && running) {
          entries = readNew(consumer);
        }
        if (!entries.isEmpty()) {
          handle(entries);
        }
      } catch (RuntimeException e) {
        if (!running) {
          return;
        }
        log.warn(
            "{} consumer {} failed: {}", settings.name(), consumer, e.getClass().getSimpleName());
        if (String.valueOf(e.getMessage()).contains("NOGROUP")) {
          groupReady = false; // Redis lost the stream (flush, restart): create the group again
        }
        pause(Duration.ofMillis(500));
      }
    }
  }

  private void ensureGroup() {
    if (groupReady) {
      return;
    }
    try {
      stream.createGroup(
          StreamCreateGroupArgs.name(settings.group()).id(StreamMessageId.ALL).makeStream());
    } catch (RedisException e) {
      if (e.getMessage() == null || !e.getMessage().contains("BUSYGROUP")) {
        throw e;
      }
    }
    groupReady = true;
  }

  private Map<StreamMessageId, Map<String, String>> claimIdle(String consumer) {
    AutoClaimResult<String, String> result =
        stream.autoClaim(
            settings.group(),
            consumer,
            settings.visibilityTimeout().toMillis(),
            TimeUnit.MILLISECONDS,
            StreamMessageId.MIN,
            settings.batchSize());
    Map<StreamMessageId, Map<String, String>> messages = result.getMessages();
    return messages == null ? Map.of() : messages;
  }

  private Map<StreamMessageId, Map<String, String>> readNew(String consumer) {
    @Nullable Map<StreamMessageId, Map<String, String>> read =
        stream.readGroup(
            settings.group(),
            consumer,
            StreamReadGroupArgs.neverDelivered()
                .count(settings.batchSize())
                .timeout(settings.pollTimeout()));
    return read == null ? Map.of() : read;
  }
}
