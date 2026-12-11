// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.modcron.nodes.gpio.device.Backend;

/** Opens {@link LineSet}s: from the test backend when one is named, else from the kernel. */
final class LineSets {

  private LineSets() {}

  static LineSet outputs(String device, int[] lines, long initial) {
    if (Backend.current() instanceof LineSetSource source) {
      return source.outputs(device, lines, initial);
    }
    return new Kernel(LineRequests.outputs(device, lines, initial));
  }

  /** The lines of one line request to the kernel. */
  private static final class Kernel implements LineSet {
    private volatile int fd;

    Kernel(int fd) {
      this.fd = fd;
    }

    @Override
    public void set(long values, long mask) {
      int f = fd;
      if (f <= 0) throw new IllegalStateException("The lines were let go");
      LineRequests.write(f, values, mask);
    }

    @Override
    public void close() {
      int f = fd;
      fd = -1;
      LineRequests.close(f);
    }
  }
}
