// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import com.modcron.node.NodeError;

/**
 * A claim refused because another node of this server holds the same thing: a mistake in the flows
 * that waiting does not mend, so a node refuses to start with it (see {@link Devices}).
 */
public final class ClaimRefused extends NodeError {
  public ClaimRefused(String words) {
    super(words);
  }
}
