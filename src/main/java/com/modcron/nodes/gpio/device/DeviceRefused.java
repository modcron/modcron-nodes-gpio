// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

/**
 * A request the plugin refuses itself, in words, before the kernel would (a line the chip does not
 * have, a line another program holds). {@link Errno#words} passes its words on as they are, however
 * deep Pi4J has wrapped it.
 */
public class DeviceRefused extends RuntimeException {
  public DeviceRefused(String words) {
    super(words);
  }
}
