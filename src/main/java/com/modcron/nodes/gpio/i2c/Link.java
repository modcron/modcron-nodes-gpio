// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.i2c;

import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.nodes.gpio.bus.Held;
import com.pi4j.io.i2c.I2C;
import com.pi4j.io.i2c.I2CConfig;

/**
 * What I2C Read and I2C Write share: a device address on a bus, held while the node runs, and one
 * transfer at a time on the bus.
 */
final class Link {

  /** The most bytes one transfer reads or writes. */
  static final int MAX_BYTES = 4096;

  static final String LIMIT_HELP =
      " At most " + MAX_BYTES + " bytes in one transfer; devices usually take far fewer.";

  final I2cBus bus;
  final int address;
  final Held<I2C> held;

  private Link(I2cBus bus, int address, Held<I2C> held) {
    this.bus = bus;
    this.address = address;
    this.held = held;
  }

  /** The link a node's settings name; nothing is opened yet. */
  static Link of(NodeHost<?> host, String busName, String addressText) throws NodeError {
    I2cBus bus = I2cBus.of(host, busName);
    int address = Addresses.address(addressText);
    String what = "the device at " + Addresses.show(address);
    Held<I2C> held =
        new Held<>(
            bus.device(),
            "address " + Addresses.show(address), // nodes at one address share it, taking turns
            what,
            "",
            "Not reaching " + Addresses.show(address) + " on " + bus.path(),
            claim ->
                claim
                    .context()
                    .i2c()
                    .create(
                        I2CConfig.newBuilder(claim.context())
                            .id(claim.ioId())
                            .bus(bus.number())
                            .device(address)
                            .build()));
    return new Link(bus, address, held);
  }

  /** "0x1a on /dev/i2c-1". */
  String where() {
    return Addresses.show(address) + " on " + bus.path();
  }

  /** A transfer to make with the device, on this node's turn. */
  @FunctionalInterface
  interface Transfer<R> {
    R with(I2C device);
  }

  /**
   * Makes a transfer on this node's turn of the bus, every failure in words.
   *
   * @param sends true when the transfer writes to the device (more than a register to read from)
   */
  <R> R transfer(NodeHost<?> host, String doing, boolean sends, Transfer<R> t)
      throws NodeError {
    try (Held.Use<I2C> use = held.use(host, "I2C bus")) {
      try {
        return t.with(use.io());
      } catch (RuntimeException e) {
        throw held.failed(host, use.io(), e, doing, sends);
      }
    }
  }
}
