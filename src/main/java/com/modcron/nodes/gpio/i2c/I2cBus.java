// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.i2c;

import com.modcron.node.Field;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.ServiceType;
import com.modcron.nodes.gpio.device.Device;
import java.util.List;

/**
 * An I2C bus: a Linux I2C bus device, {@code /dev/i2c-N}. The I2C nodes name one and a device
 * address on it. On a Raspberry Pi the header's bus (pins 3 and 5) is bus 1.
 */
@ServiceType(
    id = "i2c-bus",
    name = "I2C bus",
    description =
        "An I2C bus of the machine Modcron runs on: a Linux I2C bus device, /dev/i2c-N. On a"
            + " Raspberry Pi the 40-pin header's bus (SDA on pin 3, SCL on pin 5) is bus 1,"
            + " /dev/i2c-1, once I2C is switched on (raspi-config, or dtparam=i2c_arm=on in"
            + " config.txt). I2C Read and I2C Write name it and a device address on it; nodes on"
            + " one bus take turns. A node using it raises its alarm, in words, when the device is"
            + " not there or the server may not open it. In a container the device must be passed"
            + " in (devices: /dev/i2c-1) and the server's user given the device's group"
            + " (group_add); the server must also allow GPIO first (setting"
            + " modcron.plugins.native-access). The plugin's README shows how.",
    icon = "topology-bus")
public record I2cBus(
    @Field(
            label = "Bus",
            defaultValue = "1",
            help =
                "The bus's number: N in /dev/i2c-N. 1 is the 40-pin header of a Raspberry Pi."
                    + " i2cdetect -l on the machine lists the buses.")
        Integer bus) {

  public static final int DEFAULT_BUS = 1;

  /** The highest bus number taken. */
  static final int LAST_BUS = 255;

  /** The bus, the default when none is set. */
  public int number() {
    return bus == null ? DEFAULT_BUS : bus;
  }

  /** The device file: /dev/i2c-N. */
  public String path() {
    return "/dev/i2c-" + number();
  }

  /** What is wrong with the bus number, or null. */
  String problem() {
    return number() < 0 || number() > LAST_BUS
        ? "Bus " + number() + " is not an I2C bus number: it is N in /dev/i2c-N, such as 1."
        : null;
  }

  /** The bus a node names, refused in words if its number is not a bus's. */
  static I2cBus of(NodeHost<?> host, String name) throws NodeError {
    I2cBus b = host.service(name, I2cBus.class);
    if (b == null) b = new I2cBus(null);
    String problem = b.problem();
    if (problem != null) throw new NodeError(problem);
    return b;
  }

  /** The bus as a device, driven by the plugin's own provider. */
  Device device() {
    return new Device(path(), "I2C bus", () -> List.of(new BusDevices()));
  }
}
