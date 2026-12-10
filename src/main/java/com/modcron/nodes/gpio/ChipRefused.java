// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.modcron.node.NodeError;

/**
 * A chip service whose device is not a GPIO chip's (a mistake in the service, which waiting does
 * not mend): a node naming it refuses to start.
 */
public final class ChipRefused extends NodeError {
  public ChipRefused(String words) {
    super(words);
  }
}
