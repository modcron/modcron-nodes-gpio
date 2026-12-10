// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.bus;

import com.modcron.node.Attachment;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.Path;
import java.util.HexFormat;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Bytes for a bus, as a Modcron message carries them: an array of numbers 0 to 255, hex text, or an
 * attachment; and the bytes a bus answered, written back in one of those three forms.
 */
public final class Bytes {

  private Bytes() {}

  /** Where the bytes to send come from. */
  public static final String FROM_MESSAGE = "the Modcron message (array or hex)";

  public static final String FROM_ATTACHMENT = "an attachment";
  public static final String FIXED = "fixed (hex)";

  /** How the bytes a bus answered are written. */
  public static final String AS_ARRAY = "array of numbers";

  public static final String AS_HEX = "hex text";
  public static final String AS_ATTACHMENT = "attachment";

  public static final String CONTENT_TYPE = "application/octet-stream";

  public static final String SOURCE_HELP =
      "Where the bytes to send come from: the Modcron message (at the data path: an array of"
          + " numbers 0 to 255, such as [26, 128], or hex text, such as \"1a 80\" or \"0x1a,0x80\"),"
          + " an attachment of the Modcron message (its bytes as they are), or fixed in the node"
          + " (hex text).";

  public static final String FORM_HELP =
      "How the bytes answered are written: an array of numbers 0 to 255, hex text (\"1a 80\"), or"
          + " an attachment of the Modcron message (application/octet-stream).";

  /**
   * The bytes to send for a Modcron message.
   *
   * @param source one of {@link #FROM_MESSAGE}, {@link #FROM_ATTACHMENT}, {@link #FIXED}
   * @param where the data path, the attachment's name or the fixed hex, as the source needs
   * @param max the most bytes allowed, said in words when there are more
   * @param what what the bytes are for, in words, such as "SPI transfer"
   */
  public static byte[] toSend(Message in, String source, String where, int max, String what)
      throws NodeError {
    String s = source == null ? FROM_MESSAGE : source;
    byte[] bytes;
    switch (s) {
      case FROM_ATTACHMENT -> {
        String name = where == null ? "" : where.strip();
        Attachment a = in.attachments().get(name);
        if (a == null) {
          throw new NodeError(
              "The Modcron message has no attachment '"
                  + name
                  + "'"
                  + (in.attachments().isEmpty()
                      ? "."
                      : "; it has " + String.join(", ", in.attachments().keySet()) + ".")
                  + " The bytes for the "
                  + what
                  + " come from it.");
        }
        if (a.size() > max) throw tooMany(a.size(), max, what);
        bytes = a.copyBytes();
      }
      case FIXED -> bytes = hex(where == null ? "" : where, "the fixed bytes");
      default -> {
        String p = where == null || where.isBlank() ? "payload" : where.strip();
        JsonNode v;
        try {
          v = Path.parse(p).read(in);
        } catch (IllegalArgumentException e) {
          throw new NodeError("Not a path: " + p, e);
        }
        bytes = fromJson(v, p, max, what);
      }
    }
    if (bytes.length > max) throw tooMany(bytes.length, max, what);
    return bytes;
  }

  /** Bytes from a JSON value: an array of numbers 0 to 255 or hex text. */
  public static byte[] fromJson(JsonNode v, String where, int max, String what) throws NodeError {
    if (v == null || v.isNull() || v.isMissingNode()) {
      throw new NodeError(
          "No bytes at "
              + where
              + ": expected an array of numbers 0 to 255, such as [26, 128], or hex text, such as"
              + " \"1a 80\".");
    }
    if (v.isArray()) {
      if (v.size() > max) throw tooMany(v.size(), max, what);
      byte[] out = new byte[v.size()];
      for (int i = 0; i < v.size(); i++) {
        JsonNode e = v.get(i);
        if (!e.isIntegralNumber() || e.longValue() < 0 || e.longValue() > 255) {
          throw new NodeError(
              "Item "
                  + i
                  + " at "
                  + where
                  + " is "
                  + shown(e)
                  + ", not a byte: each item is a whole number from 0 to 255.");
        }
        out[i] = (byte) e.intValue();
      }
      return out;
    }
    if (v.isString()) {
      String text = v.stringValue();
      // two hex digits a byte, with separators and 0x: never more than about 5 characters a byte
      if (text.length() > (long) max * 5 + 16) throw tooMany(text.length() / 2, max, what);
      return hex(text, "the text at " + where);
    }
    throw new NodeError(
        "Not bytes at "
            + where
            + ": "
            + shown(v)
            + ". Expected an array of numbers 0 to 255, such as [26, 128], or hex text, such as"
            + " \"1a 80\".");
  }

  /**
   * Hex text to bytes: pairs of hex digits, optionally each with 0x, separated or not by spaces,
   * commas, colons or dashes. "1a 80", "0x1a,0x80", "1A80" and "1a:80" are the same two bytes.
   */
  public static byte[] hex(String text, String what) throws NodeError {
    String[] tokens = text.strip().split("[\\s,:;-]+");
    StringBuilder digits = new StringBuilder(text.length());
    for (String t : tokens) {
      if (t.isEmpty()) continue;
      String d = t.toLowerCase(Locale.ROOT);
      if (d.startsWith("0x")) d = d.substring(2);
      if (d.isEmpty()) throw notHex(text, what);
      if (d.length() % 2 == 1) {
        if (d.length() == 1 || t.toLowerCase(Locale.ROOT).startsWith("0x")) d = "0" + d;
        else throw notHex(text, what);
      }
      digits.append(d);
    }
    try {
      return HexFormat.of().parseHex(digits);
    } catch (IllegalArgumentException e) {
      throw notHex(text, what);
    }
  }

  /** The bytes as two hex digits each, separated by spaces: "1a 80". */
  public static String hex(byte[] bytes) {
    return HexFormat.ofDelimiter(" ").formatHex(bytes);
  }

  /** The bytes as hex, cut short for a log line. */
  public static String shortHex(byte[] bytes) {
    if (bytes.length <= 32) return hex(bytes);
    byte[] head = java.util.Arrays.copyOf(bytes, 32);
    return hex(head) + " … (" + bytes.length + " bytes)";
  }

  /** The bytes as an array of numbers 0 to 255. */
  public static ArrayNode array(byte[] bytes, JsonNodeFactory json) {
    ArrayNode a = json.arrayNode(bytes.length);
    for (byte b : bytes) a.add(b & 0xff);
    return a;
  }

  /**
   * Writes the bytes a bus answered into the Modcron message, in the form asked for.
   *
   * @param form one of {@link #AS_ARRAY}, {@link #AS_HEX}, {@link #AS_ATTACHMENT}
   * @param where the result path, or the attachment's name for {@link #AS_ATTACHMENT}
   */
  public static Message write(
      Message in, byte[] bytes, String form, String where, JsonNodeFactory json) throws NodeError {
    String f = form == null ? AS_ARRAY : form;
    if (f.equals(AS_ATTACHMENT)) {
      String name = where == null || where.isBlank() ? "bytes" : where.strip();
      return in.withAttachment(name, CONTENT_TYPE, bytes);
    }
    JsonNode value = f.equals(AS_HEX) ? json.stringNode(hex(bytes)) : array(bytes, json);
    String p = where == null || where.isBlank() ? "payload" : where.strip();
    try {
      return Path.parse(p).write(in, value);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Could not write the bytes at " + p + ": " + e.getMessage(), e);
    }
  }

  private static NodeError tooMany(long n, int max, String what) {
    return new NodeError(
        n + " bytes is more than one " + what + " takes: at most " + max + " bytes at a time.");
  }

  private static NodeError notHex(String text, String what) {
    String shown = text.length() > 40 ? text.substring(0, 37) + "..." : text;
    return new NodeError(
        "Not hex bytes in "
            + what
            + ": \""
            + shown
            + "\". Write two hex digits a byte, such as \"1a 80\" or \"0x1a,0x80\".");
  }

  private static String shown(JsonNode v) {
    String s = v.toString();
    return s.length() > 40 ? s.substring(0, 37) + "..." : s;
  }
}
