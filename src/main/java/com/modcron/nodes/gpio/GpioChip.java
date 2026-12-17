// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.modcron.node.Field;
import com.modcron.node.ServiceType;
import com.modcron.nodes.gpio.device.Device;
import com.modcron.nodes.gpio.device.Devices;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A GPIO chip: a Linux GPIO character device, {@code /dev/gpiochipN}. Every GPIO node names one and
 * a line on it. On a Raspberry Pi the 40-pin header is {@code /dev/gpiochip0}.
 */
@ServiceType(
    id = "gpio-chip",
    name = "GPIO chip",
    description =
        "A GPIO chip of the machine Modcron runs on: a Linux GPIO character device such as"
            + " /dev/gpiochip0, which is the 40-pin header of a Raspberry Pi (older Raspberry Pi 5"
            + " kernels called it /dev/gpiochip4, now a link to it; gpioinfo lists the chips). The"
            + " GPIO nodes name it and a line on it. A node using it raises its alarm, in words,"
            + " when the device is not there or the server may not open it, and refuses to start"
            + " when the device is not a GPIO chip's. In a"
            + " container the device must be passed in (devices: /dev/gpiochip0) and the server's"
            + " user given the device's group (group_add); the server must also allow GPIO"
            + " first (setting modcron.plugins.native-access). The plugin's README shows how.",
    icon = "cpu")
public record GpioChip(
    @Field(
            label = "Device",
            defaultValue = "\"" + GpioChip.DEFAULT_DEVICE + "\"",
            help =
                "The chip's device: /dev/gpiochip followed by its number. /dev/gpiochip0 is the"
                    + " 40-pin header of a Raspberry Pi. The command gpioinfo (package gpiod) lists"
                    + " the chips of a machine and their lines.")
        String device) {

  /** The 40-pin header of a Raspberry Pi. */
  public static final String DEFAULT_DEVICE = "/dev/gpiochip0";

  private static final Pattern DEVICE = Pattern.compile("/dev/gpiochip(\\d{1,3})");

  /** The device, the default when none is set. */
  public String path() {
    return device == null || device.isBlank() ? DEFAULT_DEVICE : device.strip();
  }

  /** The chip's number, or -1 if the device is not of the form /dev/gpiochipN. */
  public int number() {
    Matcher m = DEVICE.matcher(path());
    return m.matches() ? Integer.parseInt(m.group(1)) : -1;
  }

  /**
   * The chip as a device to claim lines of ({@link Devices#claim}), driven by the plugin's own
   * digital input and output providers on the GPIO character device. Every node that drives a line
   * of a chip (GPIO In, GPIO Out, PWM Out) claims it through this, so one node per line holds
   * across them all.
   */
  public Device asDevice() {
    return new Device(path(), "GPIO chip", () -> List.of(new LineInputs(), new LineOutputs()));
  }

  /**
   * What is wrong with the device's name, or null; null also means {@link #asDevice()} may be used.
   */
  public String problem() {
    return number() < 0
        ? "'"
            + path()
            + "' is not a GPIO chip's device: it is /dev/gpiochip followed by a number,"
            + " such as /dev/gpiochip0."
        : null;
  }
}
