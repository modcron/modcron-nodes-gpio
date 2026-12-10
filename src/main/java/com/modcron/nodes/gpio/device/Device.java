// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import com.pi4j.provider.Provider;
import java.util.List;
import java.util.function.Supplier;

/**
 * A device file of the machine that nodes open: a GPIO chip, an I2C bus, an SPI device or a PWM
 * chip.
 *
 * @param path the device file, such as /dev/gpiochip0
 * @param kind what it is, in words, such as "GPIO chip" (used in every refusal)
 * @param providers the Pi4J providers that drive it on real hardware (each call makes new ones)
 */
public record Device(String path, String kind, Supplier<List<Provider>> providers) {}
