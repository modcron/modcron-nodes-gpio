// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import java.util.Map;
import java.util.TreeMap;

/**
 * The Raspberry Pi's 40-pin header: which header pin each BCM line is on. Lines are named by their
 * BCM number (the chip's line offset), never by header pin.
 */
public final class Header {

  private Header() {}

  /** BCM line to header pin, for the 28 lines of the 40-pin header (every Pi since the B+). */
  static final Map<Integer, Integer> PIN_OF_LINE = pins();

  /** The highest line number the 40-pin header has. */
  static final int LAST_HEADER_LINE = 27;

  /**
   * The highest line number the nodes take: other boards' chips have more lines than a Pi's header.
   */
  public static final int LAST_LINE = 511;

  /** The help text of every line field: the picture of the header in words. */
  public static final String LINE_HELP =
      "The line's BCM number (as in GPIO17), not the header pin's number. On the Raspberry Pi's"
          + " 40-pin header, pin (BCM): 3 (2), 5 (3), 7 (4), 8 (14), 10 (15), 11 (17), 12 (18), 13"
          + " (27), 15 (22), 16 (23), 18 (24), 19 (10), 21 (9), 22 (25), 23 (11), 24 (8), 26 (7),"
          + " 29 (5), 31 (6), 32 (12), 33 (13), 35 (19), 36 (16), 37 (26), 38 (20), 40 (21); pins"
          + " 27 (0) and 28 (1) are for a HAT's memory, best left alone; lines 2 and 3 are the I2C"
          + " bus, held by the kernel when I2C is on. Pins 1 and 17 are 3.3 V, 2 and 4 are 5 V, 6,"
          + " 9, 14, 20, 25, 30, 34 and 39 are ground. Pin 1 is the square pad, at the end away"
          + " from the USB ports. Lines work at 3.3 V: 5 V on a line damages the Pi. One node per"
          + " line: a second node naming a line already in use refuses to start.";

  /** "line 17 (header pin 11)", or "line 40" for a line not on the header. */
  public static String describe(int line) {
    Integer pin = PIN_OF_LINE.get(line);
    return pin == null ? "line " + line : "line " + line + " (header pin " + pin + ")";
  }

  private static Map<Integer, Integer> pins() {
    int[][] pairs = {
      {2, 3}, {3, 5}, {4, 7}, {14, 8}, {15, 10}, {17, 11}, {18, 12}, {27, 13}, {22, 15}, {23, 16},
      {24, 18}, {10, 19}, {9, 21}, {25, 22}, {11, 23}, {8, 24}, {7, 26}, {0, 27}, {1, 28}, {5, 29},
      {6, 31}, {12, 32}, {13, 33}, {19, 35}, {16, 36}, {26, 37}, {20, 38}, {21, 40}
    };
    Map<Integer, Integer> m = new TreeMap<>();
    for (int[] p : pairs) m.put(p[0], p[1]);
    return java.util.Collections.unmodifiableMap(m);
  }
}
