// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.bus;

import com.modcron.nodes.gpio.device.MockBackend;
import com.pi4j.context.Context;
import java.util.ArrayList;
import java.util.List;

/** Finds the mock IOs the bus nodes made, in the contexts the tests' backend opened. */
public final class MockIo {

  private MockIo() {}

  /** Every IO of a type in the contexts still open, oldest context first. */
  public static <T> List<T> all(Class<T> type) {
    List<T> found = new ArrayList<>();
    for (Context c : MockBackend.OPENED) {
      try {
        for (Object io : c.registry().all().values()) {
          if (type.isInstance(io)) found.add(type.cast(io));
        }
      } catch (RuntimeException shutDown) {
        // a context already shut down
      }
    }
    return found;
  }

  /** The one IO of a type, waiting up to 2 s for a node's start (on its own thread) to make it. */
  public static <T> T one(Class<T> type) {
    for (int i = 0; i < 100; i++) {
      List<T> found = all(type);
      if (found.size() == 1) return found.get(0);
      if (found.size() > 1) throw new AssertionError(found.size() + " IOs of " + type);
      try {
        Thread.sleep(20);
      } catch (InterruptedException e) {
        throw new AssertionError(e);
      }
    }
    throw new AssertionError("No " + type.getSimpleName() + " was made");
  }
}
