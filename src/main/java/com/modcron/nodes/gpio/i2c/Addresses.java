// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.i2c;

import com.modcron.node.NodeError;
import com.modcron.node.Problem;
import java.util.List;
import java.util.Locale;

/** Device addresses and registers as the I2C nodes take them: decimal, or hex with 0x. */
final class Addresses {

  private Addresses() {}

  /** The lowest and highest 7-bit addresses a device may have (the rest are reserved by I2C). */
  static final int FIRST = 0x03;

  static final int LAST = 0x77;

  static final String ADDRESS_HELP =
      "The device's 7-bit address, in hex with 0x (0x1a) or decimal (26), from 0x03 to 0x77. The"
          + " device's data sheet gives it; i2cdetect -y 1 on the machine lists the addresses that"
          + " answer on bus 1.";

  static final String REGISTER_HELP =
      "The register (or command) the transfer starts at: written to the device first, in the same"
          + " transfer. One byte (0x80, or 0 to 255) or two (0x0102, or 256 to 65535; the high"
          + " byte first). Empty for a device without registers. May be a template, such as"
          + " {{payload.register}}.";

  /** "0x1a". */
  static String show(int address) {
    return String.format(Locale.ROOT, "0x%02x", address);
  }

  /** The address in a node's settings, refused in words if it is not one. */
  static int address(String text) throws NodeError {
    String problem = addressProblem(text);
    if (problem != null) throw new NodeError(problem);
    return number(text.strip());
  }

  static String addressProblem(String text) {
    if (text == null || text.isBlank()) {
      return "Give the device's address, such as 0x1a.";
    }
    int n;
    try {
      n = number(text.strip());
    } catch (NumberFormatException e) {
      return "'" + text.strip() + "' is not an address: write it in hex with 0x (0x1a) or decimal.";
    }
    if (n < FIRST || n > LAST) {
      return "Address "
          + text.strip()
          + " is outside 0x03 to 0x77, the addresses I2C devices have (7-bit; the others are"
          + " reserved).";
    }
    return null;
  }

  /**
   * The register's bytes: none for empty text, one byte up to 255 (or 0x and two hex digits), two
   * bytes up to 65535 (or 0x and four hex digits), the high byte first.
   */
  static byte[] register(String text) throws NodeError {
    if (text == null || text.isBlank()) return new byte[0];
    String t = text.strip();
    String lower = t.toLowerCase(Locale.ROOT);
    int n;
    try {
      n = number(t);
    } catch (NumberFormatException e) {
      throw new NodeError(
          "'" + t + "' is not a register: write it in hex with 0x (0x80) or decimal (128).");
    }
    boolean two = lower.startsWith("0x") ? lower.length() - 2 > 2 : n > 255;
    if (n < 0 || n > 0xffff || (lower.startsWith("0x") && lower.length() - 2 > 4)) {
      throw new NodeError(
          "Register " + t + " is more than two bytes: a register is 0 to 0xffff (65535).");
    }
    return two ? new byte[] {(byte) (n >> 8), (byte) n} : new byte[] {(byte) n};
  }

  static void checkRegister(String field, String text, List<Problem> problems) {
    if (text == null || text.isBlank() || text.contains("{{")) return;
    try {
      register(text);
    } catch (NodeError e) {
      problems.add(Problem.error(field, e.getMessage()));
    }
  }

  private static int number(String t) {
    String lower = t.toLowerCase(Locale.ROOT);
    if (lower.startsWith("0x")) {
      String digits = lower.substring(2);
      if (digits.isEmpty() || digits.length() > 8) throw new NumberFormatException(t);
      return Integer.parseInt(digits, 16);
    }
    if (lower.length() > 9) throw new NumberFormatException(t);
    return Integer.parseInt(lower);
  }
}
