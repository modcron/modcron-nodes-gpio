// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.spi;

import com.modcron.node.Field;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.ServiceType;
import com.modcron.nodes.gpio.device.Device;
import java.util.ArrayList;
import java.util.List;

/**
 * An SPI device: a bus and a chip select of the machine, {@code /dev/spidevB.C}, with the mode and
 * speed the device on it talks at. SPI Transfer names one.
 */
@ServiceType(
    id = "spi-device",
    name = "SPI device",
    description =
        "An SPI device of the machine Modcron runs on: a bus and chip select, the Linux SPI"
            + " device /dev/spidevB.C, with the mode and speed the device wired to it talks at. On"
            + " a Raspberry Pi the 40-pin header's bus is 0 (MOSI pin 19, MISO pin 21, SCLK pin"
            + " 23), with chip select 0 on pin 24 and 1 on pin 26, once SPI is switched on"
            + " (raspi-config, or dtparam=spi=on in config.txt). SPI Transfer names it; nodes on"
            + " one SPI device take turns. A node using it raises its alarm, in words, when the"
            + " device is not there or the server may not open it. In a container the device must"
            + " be passed in (devices: /dev/spidev0.0) and the server's user given the device's"
            + " group (group_add); the server must also allow GPIO first (setting"
            + " modcron.plugins.native-access). The plugin's README shows how.",
    icon = "arrows-exchange")
public record SpiDevice(
    @Field(
            label = "Bus",
            defaultValue = "0",
            help = "The bus: B in /dev/spidevB.C. 0 is the 40-pin header of a Raspberry Pi.")
        Integer bus,
    @Field(
            label = "Chip select",
            defaultValue = "0",
            help =
                "The chip select: C in /dev/spidevB.C. On a Raspberry Pi's header 0 is pin 24"
                    + " (CE0), 1 is pin 26 (CE1).")
        Integer chipSelect,
    @Field(
            label = "Mode",
            defaultValue = "0",
            help =
                "The SPI mode, 0 to 3, from the device's data sheet: the clock's idle level"
                    + " (CPOL) and the edge data is read on (CPHA). 0 is the most common.")
        Integer mode,
    @Field(
            label = "Speed (Hz)",
            defaultValue = "1000000",
            help =
                "The clock speed in hertz, at most the device's data sheet allows; from "
                    + SpiDevice.MIN_SPEED
                    + " Hz to "
                    + SpiDevice.MAX_SPEED
                    + " Hz (50 MHz). The controller uses the nearest speed it can make at or below"
                    + " it. 1000000 (1 MHz) suits most devices.")
        Integer speed) {

  public static final int MIN_SPEED = 1_000;
  public static final int MAX_SPEED = 50_000_000;

  /** The highest bus number Pi4J takes. */
  static final int LAST_BUS = 6;

  static final int LAST_CHIP_SELECT = 15;

  int busNumber() {
    return bus == null ? 0 : bus;
  }

  int chipSelectNumber() {
    return chipSelect == null ? 0 : chipSelect;
  }

  int modeNumber() {
    return mode == null ? 0 : mode;
  }

  int hertz() {
    return speed == null ? 1_000_000 : speed;
  }

  /** The device file: /dev/spidevB.C. */
  public String path() {
    return "/dev/spidev" + busNumber() + "." + chipSelectNumber();
  }

  /** What is wrong with the settings, in words; empty when nothing is. */
  List<String> problems() {
    List<String> p = new ArrayList<>();
    if (busNumber() < 0 || busNumber() > LAST_BUS) {
      p.add("Bus " + busNumber() + " is not an SPI bus number: 0 to " + LAST_BUS + ".");
    }
    if (chipSelectNumber() < 0 || chipSelectNumber() > LAST_CHIP_SELECT) {
      p.add("Chip select " + chipSelectNumber() + " is not one: 0 to " + LAST_CHIP_SELECT + ".");
    }
    if (modeNumber() < 0 || modeNumber() > 3) {
      p.add("Mode " + modeNumber() + " is not an SPI mode: 0, 1, 2 or 3.");
    }
    if (hertz() < MIN_SPEED || hertz() > MAX_SPEED) {
      p.add(
          "A speed of "
              + hertz()
              + " Hz is outside what the SPI nodes take: "
              + MIN_SPEED
              + " Hz to "
              + MAX_SPEED
              + " Hz (50 MHz).");
    }
    return p;
  }

  /** The SPI device a node names, refused in words if its settings are not right. */
  static SpiDevice of(NodeHost<?> host, String name) throws NodeError {
    SpiDevice d = host.service(name, SpiDevice.class);
    if (d == null) d = new SpiDevice(null, null, null, null);
    List<String> p = d.problems();
    if (!p.isEmpty()) throw new NodeError("SPI device '" + name + "': " + String.join(" ", p));
    return d;
  }

  /** The SPI device as a device file, driven by the plugin's own provider. */
  Device device() {
    return new Device(path(), "SPI device", () -> List.of(new Spidevs()));
  }
}
