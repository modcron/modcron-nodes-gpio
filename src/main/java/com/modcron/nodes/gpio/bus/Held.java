// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.bus;

import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.nodes.gpio.device.ClaimRefused;
import com.modcron.nodes.gpio.device.Device;
import com.modcron.nodes.gpio.device.Errno;
import com.pi4j.io.IO;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A bus node's use of a shared IO ({@link Shared}) while it runs. It follows the plugin's rule for
 * starting (docs/adr/0002): a node refuses to start only for a mistake waiting does not mend (other
 * settings for the same device); when the device is not there or may not be
 * opened, the node starts, raises its alarm, and each Modcron message tries again.
 *
 * @param <T> the IO, such as an I2C device or an SPI device
 */
public final class Held<T extends IO<?, ?, ?>> {

  private final Device device;
  private final String key;
  private final String what;
  private final String settings;
  private final String alarmPrefix;
  private final Shared.Maker<T> maker;
  private volatile boolean joined;

  /**
   * @param key what is shared on the device, such as "address 0x1a"
   * @param what the same in words, such as "the device at 0x1a"
   * @param settings the settings the IO is made with, in words ("" when it has none)
   * @param alarmPrefix the start of the node's alarm, such as "Not reaching 0x1a on /dev/i2c-1"
   */
  public Held(
      Device device,
      String key,
      String what,
      String settings,
      String alarmPrefix,
      Shared.Maker<T> maker) {
    this.device = device;
    this.key = key;
    this.what = what;
    this.settings = settings;
    this.alarmPrefix = alarmPrefix;
    this.maker = maker;
  }

  /** Settings read at start, before anything is opened. */
  @FunctionalInterface
  public interface Settings<S> {
    S read() throws NodeError;
  }

  /**
   * Reads a node's settings at its start; a mistake in them (a bus number or address that is no
   * such) is written to the node log before the start fails, as every refusal to start is.
   */
  public static <S> S mistake(NodeHost<?> host, Settings<S> settings) throws NodeError {
    try {
      return settings.read();
    } catch (NodeError mistake) {
      host.log().error(mistake.getMessage() + " Not starting.");
      throw mistake;
    }
  }

  /** "the device at 0x1a of /dev/i2c-1". */
  public String what() {
    return what + " of " + device.path();
  }

  /**
   * At the node's start: opens, or raises the alarm; refuses only for a mistake, written to the
   * node log first.
   */
  public void start(NodeHost<?> host) throws NodeError {
    try {
      open(host);
      host.log().info("Using " + what() + ".");
    } catch (ClaimRefused mistake) {
      host.log().error(mistake.getMessage() + " Not starting.");
      throw mistake; // waiting does not mend these: the node refuses to start
    } catch (NodeError | RuntimeException notNow) {
      String why =
          notNow instanceof NodeError ? notNow.getMessage() : Errno.words(notNow, "open", what());
      host.alarm(alarmPrefix + ": " + why);
      host.log().warn(why + " Each Modcron message tries again.");
    }
  }

  /** The IO, opened now if it is not open (raising the alarm if that fails, ending it if not). */
  public T io(NodeHost<?> host) throws NodeError {
    boolean was = joined;
    T io;
    try {
      io = open(host);
    } catch (NodeError e) {
      host.alarm(alarmPrefix + ": " + e.getMessage());
      throw e;
    }
    if (!was) host.clearAlarm();
    return io;
  }

  /**
   * A failure of the IO, in words. When it says the device has gone, the IO is let go for every
   * node using it (the next Modcron message opens it again) and the alarm raised.
   *
   * @param doing "read from", "write to"
   * @param sent true when bytes that change the device may already have gone out (a write, an SPI
   *     transfer): the words then say it may have been carried out
   */
  public NodeError failed(
      NodeHost<?> host, IO<?, ?, ?> io, RuntimeException e, String doing, boolean sent) {
    String words = Errno.words(e, doing, what());
    if (sent) {
      words =
          words
              + " Some or all of the bytes may have reached the device before it failed: check"
              + " the device before sending them again.";
    }
    int n = Errno.of(e);
    if (n == Errno.ENODEV || n == Errno.ENOENT || n == Errno.EIO) {
      Shared.reset(device, key, io);
      joined = false;
      host.alarm(alarmPrefix + ": " + words);
    }
    return new NodeError(words, e);
  }

  /**
   * The IO and this node's turn on the device: one transfer at a time per device, in the order the
   * nodes asked. Close the turn when the transfer is done.
   *
   * @param kind the device in words, such as "I2C bus"
   */
  public Use<T> use(NodeHost<?> host, String kind) throws NodeError {
    T io = io(host);
    ReentrantLock lock = Shared.turns(device, key);
    if (lock == null) {
      throw new NodeError(
          what() + " was let go meanwhile (its device failed); the next Modcron message opens it.");
    }
    return new Use<>(io, Turns.take(lock, device.path(), kind));
  }

  /** An IO with this node's turn on its device. */
  public record Use<T>(T io, Turns.Turn turn) implements AutoCloseable {
    @Override
    public void close() {
      turn.close();
    }
  }

  /** The node no longer uses the IO. */
  public void letGo(NodeHost<?> host) {
    joined = false;
    Shared.leave(device, key, host.node().id());
  }

  private T open(NodeHost<?> host) throws NodeError {
    T io = Shared.join(device, key, what, host.node(), settings, maker);
    joined = true;
    return io;
  }
}
