// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.modcron.node.Overloaded;
import com.modcron.node.TriggerDisabled;
import com.modcron.node.TriggerHost;
import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.node.ObjectNode;

/**
 * Between a line's edges and the flow: the edges the chip reports wait in a bounded queue, and a
 * thread of the node's own takes them, debounces them and sends one Modcron message per edge that
 * is wanted. Reporting an edge never waits: when edges come faster than the flow takes them and the
 * queue is full, the newest are left out and counted ({@link #takeLeftOut()}), so a burst of
 * thousands of edges a second neither holds up the chip's watcher nor grows the heap.
 */
final class EdgeFeed implements AutoCloseable {

  /** How many edges may wait. A message each is far larger; this bounds the memory to a few KB. */
  static final int QUEUE = 1024;

  private record Edge(boolean high, Instant at, long nanos, boolean initial) {}

  private final TriggerHost<?> host;
  private final int line;
  private final String device;
  private final String edges;
  private final long debounceNanos;
  private final BlockingQueue<Edge> queue = new ArrayBlockingQueue<>(QUEUE);
  private final AtomicLong leftOut = new AtomicLong();
  private final Thread thread;
  private volatile boolean closed;

  /**
   * The last level seen (sent or not), or null before the first. Only the feed's thread uses it.
   */
  private Boolean last;

  /** The level last seen, for a node that opens the line again (null if none). */
  private volatile Boolean lastSeen;

  EdgeFeed(TriggerHost<?> host, int line, String device, String edges, long debounceMillis) {
    this.host = host;
    this.line = line;
    this.device = device;
    this.edges = edges;
    this.debounceNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0, debounceMillis));
    this.thread = Thread.ofVirtual().name("gpio-in-line-" + line).unstarted(this::run);
  }

  void start() {
    thread.start();
  }

  /** An edge from the chip: never waits. */
  void edge(boolean high) {
    if (closed) return;
    // host.now(): the engine's clock, the one the flow's times are on
    if (!queue.offer(new Edge(high, host.now(), System.nanoTime(), false)))
      leftOut.incrementAndGet();
  }

  /** The line's level when the node starts (or opens the line again), sent as such if asked. */
  void initial(boolean high, boolean send) {
    if (closed) return;
    if (!queue.offer(new Edge(high, host.now(), System.nanoTime(), send)))
      leftOut.incrementAndGet();
  }

  /** Edges left out since the last call. */
  long takeLeftOut() {
    return leftOut.getAndSet(0);
  }

  Boolean lastSeen() {
    return lastSeen;
  }

  private void run() {
    Edge pending = null;
    try {
      while (!closed) {
        Edge e;
        if (pending == null) {
          e = queue.poll(1, TimeUnit.SECONDS);
        } else {
          long wait = pending.nanos + debounceNanos - System.nanoTime();
          e = wait <= 0 ? queue.poll() : queue.poll(wait, TimeUnit.NANOSECONDS);
        }
        if (e != null) {
          if (e.initial || last == null) {
            pending = null;
            settle(e);
          } else if (debounceNanos == 0) {
            settle(e);
          } else {
            pending = e; // a later edge within the debounce time replaces it
          }
          continue;
        }
        if (pending != null && System.nanoTime() - pending.nanos >= debounceNanos) {
          settle(pending);
          pending = null;
        }
      }
    } catch (InterruptedException | TriggerDisabled stopped) {
      // the node stopped
    }
  }

  /** A level that held (or an edge, without debounce): sent if it is a change and wanted. */
  private void settle(Edge e) {
    Boolean before = last;
    last = e.high;
    lastSeen = e.high;
    if (e.initial) {
      send(e, "initial");
      return;
    }
    if (before == null || before == e.high) return; // the first level seen, or no change
    String edge = e.high ? GpioIn.RISING : GpioIn.FALLING;
    if (edges.equals(GpioIn.BOTH) || edges.equals(edge)) send(e, edge);
  }

  private void send(Edge e, String edge) {
    ObjectNode p = host.json().objectNode();
    p.put("line", line);
    p.put("level", e.high ? 1 : 0);
    p.put("edge", edge);
    p.put("at", e.at.toString());
    p.put("chip", device);
    try {
      host.emit("out", host.newMessage(p));
    } catch (Overloaded full) {
      leftOut.incrementAndGet(); // the engine counts it as refused too
    }
  }

  @Override
  public void close() {
    closed = true;
    thread.interrupt();
    try {
      thread.join(2000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
