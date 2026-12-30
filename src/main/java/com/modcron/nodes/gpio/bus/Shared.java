// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.bus;

import com.modcron.node.NodeError;
import com.modcron.node.NodeInfo;
import com.modcron.nodes.gpio.device.Claim;
import com.modcron.nodes.gpio.device.ClaimRefused;
import com.modcron.nodes.gpio.device.Device;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.Errno;
import com.pi4j.io.IO;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * IOs that several nodes use together: every node talking to the device at one I2C address, or to
 * one SPI device, shares one Pi4J IO (Pi4J allows one per address in a context). The IO is made
 * under a claim (see {@link Devices}) by the first node and let go with the last. Nodes asking for
 * other settings of the same thing (another SPI mode, say) are refused: one device is wired there.
 */
public final class Shared {

  private Shared() {}

  /** Makes the IO under a claim, with the claim's context and IO id. */
  @FunctionalInterface
  public interface Maker<T> {
    T make(Claim claim);
  }

  private static final Map<String, Entry> ENTRIES = new HashMap<>();

  private static final class Entry {
    final Claim claim;
    final IO<?, ?, ?> io;
    final String settings;
    final Map<String, String> users = new LinkedHashMap<>(); // node id to name

    Entry(Claim claim, IO<?, ?, ?> io, String settings) {
      this.claim = claim;
      this.io = io;
      this.settings = settings;
    }
  }

  private static String key(Device device, String key) {
    return device.path() + "\n" + key;
  }

  /**
   * The IO for a node, made if no node uses it yet. The same node asking again gets the same IO.
   *
   * @param key what is shared on the device, such as "address 0x1a"
   * @param settings the settings the IO is made with, in words; a node asking for others is refused
   */
  @SuppressWarnings("unchecked")
  public static <T extends IO<?, ?, ?>> T join(
      Device device, String key, String what, NodeInfo node, String settings, Maker<T> maker)
      throws NodeError {
    synchronized (ENTRIES) {
      Entry e = ENTRIES.get(key(device, key));
      if (e == null) {
        Claim claim = Devices.claim(device, key, what, node);
        T made;
        try {
          made = claim.hold(maker.make(claim));
        } catch (RuntimeException failed) {
          claim.close();
          throw new NodeError(Errno.words(failed, "open", claim.what()), failed);
        }
        e = new Entry(claim, made, settings);
        ENTRIES.put(key(device, key), e);
      } else if (!Objects.equals(e.settings, settings) && !onlyUser(e, node)) {
        String other = e.users.entrySet().stream().filter(u -> !u.getKey().equals(node.id()))
            .map(Map.Entry::getValue).findFirst().orElse("another node");
        // what to do comes first, as in Devices.claim
        throw new ClaimRefused(
            capitalised(what)
                + " is already used by node '"
                + other
                + "' with other settings: give every node the same ones. One device is wired"
                + " there, so use one service. It has "
                + e.settings
                + "; this node asks for "
                + settings
                + ". Device "
                + device.path()
                + ".");
      } else if (!Objects.equals(e.settings, settings)) {
        // the only user, restarted with new settings: make the IO again
        drop(e);
        return join(device, key, what, node, settings, maker);
      }
      e.users.put(node.id(), name(node));
      return (T) e.io;
    }
  }

  /** The device's turns, for a node using the IO, or null if it is not open. */
  public static ReentrantLock turns(Device device, String key) {
    synchronized (ENTRIES) {
      Entry e = ENTRIES.get(key(device, key));
      return e == null ? null : e.claim.turns();
    }
  }

  /** The node no longer uses the IO; the last one out lets it go. */
  public static void leave(Device device, String key, String nodeId) {
    Entry closing = null;
    synchronized (ENTRIES) {
      Entry e = ENTRIES.get(key(device, key));
      if (e != null && e.users.remove(nodeId) != null && e.users.isEmpty()) {
        ENTRIES.remove(key(device, key));
        closing = e;
      }
    }
    if (closing != null) closing.claim.close();
  }

  /**
   * The IO failed as a device that has gone does: it is let go for every node using it, and the
   * next transfer of any of them makes it again.
   */
  public static void reset(Device device, String key, IO<?, ?, ?> failed) {
    synchronized (ENTRIES) {
      Entry e = ENTRIES.get(key(device, key));
      if (e != null && e.io == failed) drop(e);
    }
  }

  /** How many shared IOs are open: for tests. */
  public static int open() {
    synchronized (ENTRIES) {
      return ENTRIES.size();
    }
  }

  private static void drop(Entry e) {
    ENTRIES.values().remove(e);
    e.claim.close();
  }

  private static boolean onlyUser(Entry e, NodeInfo node) {
    return e.users.size() == 1 && e.users.containsKey(node.id());
  }

  private static String name(NodeInfo node) {
    return node.name() == null || node.name().isBlank() ? node.id() : node.name();
  }

  private static String capitalised(String s) {
    return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }
}
