// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

/**
 * Several output lines of one chip, taken in one line request, so that any of them can change in
 * one call. Line i is bit i of the values given.
 */
public interface LineSet extends AutoCloseable {

  /**
   * Drives the lines whose bit is set in {@code mask} to the level of the same bit in {@code
   * values}, all in one call to the kernel; the other lines are left as they are.
   *
   * @throws RuntimeException when the chip has gone or the kernel refuses; {@link
   *     com.modcron.nodes.gpio.device.Errno#words} says it in words
   */
  void set(long values, long mask);

  /** Lets the lines go: they keep driving their last level on a Raspberry Pi. */
  @Override
  void close();
}
