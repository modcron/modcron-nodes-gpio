// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.Problem;
import java.util.List;

/**
 * What every node driving a line of a chip shares (GPIO In, GPIO Out, PWM Out): help texts, the
 * chip it names, the line check.
 */
public final class Help {

  private Help() {}

  public static final String CHIP =
      "The GPIO chip service: the device, /dev/gpiochip0 on a Raspberry Pi. Add one under Services"
          + " (GPIO chip) and choose it here.";

  /** The chip service a node names, refused in words if its device is not a GPIO chip's. */
  public static GpioChip chip(NodeHost<?> host, String name) throws NodeError {
    GpioChip chip = host.service(name, GpioChip.class);
    if (chip == null) chip = new GpioChip(null);
    String problem = chip.problem();
    if (problem != null) throw new ChipRefused(problem);
    return chip;
  }

  public static void checkLine(String field, Integer line, List<Problem> problems) {
    if (line == null) {
      problems.add(Problem.error(field, "Choose the line, by its BCM number (GPIO17 is 17)."));
    } else if (line < 0 || line > Header.LAST_LINE) {
      problems.add(
          Problem.error(
              field, "A line is a BCM number from 0 to " + Header.LAST_LINE + ", such as 17."));
    } else if (line > Header.LAST_HEADER_LINE) {
      problems.add(
          Problem.warning(
              field,
              "Line "
                  + line
                  + " is not on a Raspberry Pi's 40-pin header (lines 0 to 27). Right for another"
                  + " board or chip; on a Raspberry Pi the lines above 27 are the board's own (fan,"
                  + " PCIe, USB, camera): never use them."));
    } else if (line <= 1) {
      problems.add(
          Problem.warning(
              field,
              "Lines 0 and 1 (header pins 27 and 28) are for a HAT's memory: best left alone."));
    }
  }
}
