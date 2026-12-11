// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.modcron.nodes.gpio.device.MockBackend.FakeLines;
import java.io.ByteArrayOutputStream;
import java.util.List;

/** What a chip on the data and clock lines would have read: the data at each edge away from idle. */
final class FrameBits {

  private FrameBits() {}

  /** The APA102 frame for 8 pixels: 4 zero bytes, then per pixel 0xE0|brightness, B, G, R, 4 ones. */
  static byte[] blinkt(int brightness, int[][] rgb) {
    ByteArrayOutputStream f = new ByteArrayOutputStream();
    f.write(new byte[4], 0, 4);
    for (int[] p : rgb) {
      f.write(0xE0 | brightness);
      f.write(p[2]);
      f.write(p[1]);
      f.write(p[0]);
    }
    for (int i = 0; i < 4; i++) f.write(0xFF);
    return f.toByteArray();
  }

  /** Eight pixels with distinct colours, brightness 7 (so every bit pattern differs). */
  static byte[] blinkt() {
    int[][] rgb = new int[8][];
    for (int i = 0; i < 8; i++) rgb[i] = new int[] {i * 32, 255 - i * 32, 5 + i * 17};
    return blinkt(7, rgb);
  }

  /** The bits read at each edge away from idle, as a string of 0 and 1. */
  static String read(List<Long> levels, long initial, int dataBit, int clockBit, boolean idleHigh) {
    StringBuilder bits = new StringBuilder();
    long before = initial;
    for (long now : levels) {
      boolean wasIdle = (((before >> clockBit) & 1) == 1) == idleHigh;
      boolean isIdle = (((now >> clockBit) & 1) == 1) == idleHigh;
      if (wasIdle && !isIdle) bits.append((now >> dataBit) & 1);
      before = now;
    }
    return bits.toString();
  }

  static String read(FakeLines lines, boolean idleHigh) {
    return read(lines.levels, lines.initial, 0, 1, idleHigh);
  }

  /** The bytes as a string of bits, most significant bit of each first, or least. */
  static String bits(byte[] bytes, boolean msbFirst) {
    StringBuilder s = new StringBuilder();
    for (byte b : bytes) {
      for (int n = 0; n < 8; n++) s.append((b >> (msbFirst ? 7 - n : n)) & 1);
    }
    return s.toString();
  }
}
