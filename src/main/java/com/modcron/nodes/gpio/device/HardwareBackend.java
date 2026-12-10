// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import com.modcron.node.NodeError;
import com.pi4j.Pi4J;
import com.pi4j.context.Context;
import com.pi4j.provider.Provider;
import java.util.List;

/**
 * The real devices: checks the device can be reached ({@link DeviceAccess}) and builds a Pi4J
 * context with the device's own providers, by hand. Nothing is found by scanning the class path, no
 * JVM shutdown hook is added (the server stops the nodes, which shut the context down), and Pi4J's
 * own FFM providers are never used: they refuse by group names that a container does not have.
 */
final class HardwareBackend implements Backend {

  @Override
  public Context open(Device device) throws NodeError {
    DeviceAccess.check(device);
    List<Provider> providers = device.providers().get();
    try {
      return Pi4J.newContextBuilder()
          .noAutoDetect()
          .noAutoInject()
          .disableShutdownHook()
          .add(providers.toArray(Provider[]::new))
          .build();
    } catch (RuntimeException e) {
      throw new NodeError(Errno.words(e, "open the " + device.kind(), device.path()), e);
    }
  }
}
