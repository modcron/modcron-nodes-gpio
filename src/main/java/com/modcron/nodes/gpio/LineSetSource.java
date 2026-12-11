// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

/**
 * Where a {@link LineSet} comes from. The kernel's GPIO character device on a server; a test's
 * backend (named by the system property that names it, {@link
 * com.modcron.nodes.gpio.device.Backend#TEST_BACKEND}) may be one too, to stand in for a chip.
 */
public interface LineSetSource {

  /**
   * Requests the lines as outputs, in one request, each at its level in {@code initial} (bit i for
   * line i) from the start.
   */
  LineSet outputs(String device, int[] lines, long initial);
}
