// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import com.modcron.node.NodeError;
import com.pi4j.context.Context;

/**
 * What opens a device: a Pi4J context whose providers drive it. On a server it is {@link
 * HardwareBackend}; the tests put Pi4J's mock providers in its place.
 */
public interface Backend {

  /**
   * Opens the device: checks that it can be reached and returns a context for it, or says in words
   * why not. Called once per device while any node uses it; the context is shut down when the last
   * one stops.
   */
  Context open(Device device) throws NodeError;

  /** The system property naming a test backend's class. Not a server setting: tests only. */
  String TEST_BACKEND = "modcron-test.gpio.backend";

  /** The backend of this server: the hardware, unless a test named another. */
  static Backend current() {
    String name = System.getProperty(TEST_BACKEND);
    if (name == null || name.isBlank()) return new HardwareBackend();
    try {
      return (Backend)
          Class.forName(name, true, Backend.class.getClassLoader())
              .getDeclaredConstructor()
              .newInstance();
    } catch (ReflectiveOperationException | ClassCastException e) {
      throw new IllegalStateException("No GPIO test backend " + name + ": " + e, e);
    }
  }
}
