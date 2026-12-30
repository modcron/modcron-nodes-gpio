// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import com.modcron.node.NodeError;
import com.modcron.node.NodeInfo;
import com.pi4j.context.Context;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The devices in use in this server and which node holds what on each. One Pi4J context per device,
 * opened by the first claim and shut down when the last claim on it is let go, so nothing outlives
 * the last node: a replaced plugin leaves no context, thread or open device behind.
 *
 * <p>What a claim holds is named by a key (a GPIO line's number, say): one node per key and device.
 * A second node claiming it is refused ({@link ClaimRefused}), naming the node that holds it. The
 * same node claiming again (a restarted instance whose old one never stopped) takes it over.
 */
public final class Devices {

  private Devices() {}

  /** Open devices by path. Empty when no node holds anything. */
  private static final Map<String, Open> OPEN = new HashMap<>();

  private static final class Open {
    final Context context;
    final Map<String, Claim> claims = new HashMap<>();
    final ReentrantLock turns = new ReentrantLock(true);

    Open(Context context) {
      this.context = context;
    }
  }

  /**
   * Claims something on a device for a node, opening the device if no node uses it yet.
   *
   * @param key what is claimed, unique on the device (a line's number)
   * @param what the same in words, for refusals ("line 17 (header pin 11)")
   */
  public static Claim claim(Device device, String key, String what, NodeInfo node)
      throws NodeError {
    Backend backend;
    try {
      backend = Backend.current();
    } catch (RuntimeException e) {
      throw new NodeError(
          "Could not open the " + device.kind() + " " + device.path() + ": " + e.getMessage(), e);
    }
    return claim(device, key, what, node, backend);
  }

  static Claim claim(Device device, String key, String what, NodeInfo node, Backend backend)
      throws NodeError {
    Claim stale;
    Claim claim;
    synchronized (OPEN) {
      Open open = OPEN.get(device.path());
      if (open == null) {
        try {
          open = new Open(backend.open(device));
        } catch (RuntimeException e) {
          // anything the backend did not put in words itself: never a crash without words
          throw new NodeError(Errno.words(e, "open the " + device.kind(), device.path()), e);
        }
        OPEN.put(device.path(), open);
      }
      stale = open.claims.get(key);
      if (stale != null && !stale.nodeId.equals(node.id())) {
        String flow =
            stale.flowName == null || stale.flowName.isBlank()
                ? ""
                : " in flow '" + stale.flowName + "'";
        // What to do comes first: a start refusal can reach the operator cut off at its end.
        throw new ClaimRefused(
            capitalised(what)
                + " is already used by node '"
                + stale.nodeName
                + "': pick another, or remove one node. Only one node may use it. Device "
                + device.path()
                + (flow.isEmpty() ? "" : ", used" + flow)
                + ".");
      }
      claim = new Claim(device, key, what, node, open.context, open.turns);
      open.claims.put(key, claim);
    }
    if (stale != null) stale.dropIo();
    return claim;
  }

  /** Lets go of a claim; the device's context is shut down when it was the last. */
  static void release(Claim claim) {
    Context toShut = null;
    synchronized (OPEN) {
      Open open = OPEN.get(claim.device.path());
      if (open != null && open.claims.get(claim.key) == claim) {
        open.claims.remove(claim.key);
        if (open.claims.isEmpty()) {
          OPEN.remove(claim.device.path());
          toShut = open.context;
        }
      }
    }
    claim.dropIo();
    if (toShut != null) {
      try {
        toShut.shutdown();
      } catch (RuntimeException ignored) {
        // its IO is already shut down; a context that fails its own shutdown holds nothing more
      }
    }
  }

  /** How many devices are open: for tests, which check that nothing is left behind. */
  public static int openDevices() {
    synchronized (OPEN) {
      return OPEN.size();
    }
  }

  private static String capitalised(String s) {
    return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }
}
