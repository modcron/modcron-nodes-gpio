// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.bus;

import com.modcron.node.NodeError;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Nodes sharing a bus take turns: one transfer at a time per device, in the order they asked (the
 * device's fair lock, {@code Claim.turns()}). A node that waits longer than the limit is refused in
 * words rather than held.
 */
public final class Turns {

  private Turns() {}

  /** How long a node waits for its turn on a bus before it is refused. */
  public static final Duration WAIT = Duration.ofSeconds(5);

  /** A turn on a device: closing it lets the next node go. */
  public interface Turn extends AutoCloseable {
    @Override
    void close();
  }

  /**
   * Waits for this node's turn on a device, at most {@link #WAIT}.
   *
   * @param lock the device's turns
   * @param device the device file, such as /dev/i2c-1
   * @param kind what it is in words, such as "I2C bus"
   */
  public static Turn take(ReentrantLock lock, String device, String kind) throws NodeError {
    return take(lock, device, kind, WAIT);
  }

  static Turn take(ReentrantLock lock, String device, String kind, Duration wait)
      throws NodeError {
    boolean got;
    try {
      got = lock.tryLock(wait.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new NodeError(
          "Stopped while waiting for a turn on the " + kind + " " + device + ".", e);
    }
    if (!got) {
      throw new NodeError(
          "The "
              + kind
              + " "
              + device
              + " was busy with other nodes for "
              + (wait.toMillis() < 1000 ? wait.toMillis() + " ms" : wait.toSeconds() + " s")
              + ", so this transfer was not made. Nodes on one bus take turns; one of them may"
              + " be sending a lot.");
    }
    return lock::unlock;
  }
}
