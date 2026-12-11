// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import com.modcron.node.NodeInfo;
import com.pi4j.context.Context;
import com.pi4j.io.IO;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A node's hold on something of a device, such as a GPIO line (see {@link Devices}). It owns the
 * Pi4J IO made for it and shuts that down when it is let go.
 */
public final class Claim implements AutoCloseable {

  private static final AtomicLong IDS = new AtomicLong();

  final Device device;
  final String key;
  final String what;
  final String nodeId;
  final String nodeName;
  final String flowName;
  private final Context context;
  private final ReentrantLock turns;
  private final String ioId;
  private IO<?, ?, ?> io;
  private AutoCloseable other;
  private boolean closed;

  Claim(
      Device device, String key, String what, NodeInfo node, Context context, ReentrantLock turns) {
    this.device = device;
    this.key = key;
    this.what = what;
    this.nodeId = node.id();
    this.nodeName = node.name() == null || node.name().isBlank() ? node.id() : node.name();
    this.flowName = node.flowName();
    this.context = context;
    this.turns = turns;
    this.ioId = "modcron-" + IDS.incrementAndGet();
  }

  /** The device's Pi4J context, to make the IO with. */
  public Context context() {
    return context;
  }

  /** An id for the IO made under this claim, unique in the server (Pi4J's registry needs one). */
  public String ioId() {
    return ioId;
  }

  /**
   * The device's turns: one lock per open device, shared by every claim on it (fair, so nodes on
   * one bus take turns in order). Hold it around a whole transaction on a shared bus.
   */
  public ReentrantLock turns() {
    return turns;
  }

  /** The device. */
  public Device device() {
    return device;
  }

  /** "line 17 (header pin 11) of /dev/gpiochip0". */
  public String what() {
    return what + " of " + device.path();
  }

  /**
   * Records the IO made under this claim, so that letting go shuts it down. If the claim was let go
   * meanwhile (another instance of the same node took it over), the IO is shut down at once and
   * this throws.
   */
  public synchronized <T extends IO<?, ?, ?>> T hold(T made) {
    if (closed) {
      shut(made);
      throw new IllegalStateException(what() + " was taken over by a newer instance of the node");
    }
    io = made;
    return made;
  }

  /**
   * Records something else the node opened under this claim that is not a Pi4J IO (a request for
   * several lines at once), so that letting go closes it too. If the claim was let go meanwhile,
   * it is closed at once and this throws.
   */
  public synchronized <T extends AutoCloseable> T holdOther(T made) {
    if (closed) {
      closeQuietly(made);
      throw new IllegalStateException(what() + " was taken over by a newer instance of the node");
    }
    other = made;
    return made;
  }

  /** Lets go: the IO is shut down and the device closed if no other node uses it. */
  @Override
  public void close() {
    Devices.release(this);
  }

  void dropIo() {
    IO<?, ?, ?> held;
    AutoCloseable otherHeld;
    synchronized (this) {
      closed = true;
      held = io;
      io = null;
      otherHeld = other;
      other = null;
    }
    if (held != null) shut(held);
    if (otherHeld != null) closeQuietly(otherHeld);
  }

  private static void closeQuietly(AutoCloseable made) {
    try {
      made.close();
    } catch (Exception ignored) {
      // nothing more can be done for lines of a device that has gone
    }
  }

  private void shut(IO<?, ?, ?> made) {
    try {
      context.shutdown(made.id());
    } catch (RuntimeException e) {
      try {
        made.shutdownInternal(context);
      } catch (RuntimeException ignored) {
        // nothing more can be done for an IO whose device has gone
      }
    }
  }
}
