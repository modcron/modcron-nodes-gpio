// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Path;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import com.modcron.nodes.gpio.device.Claim;
import com.modcron.nodes.gpio.device.ClaimRefused;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.Errno;
import com.pi4j.io.gpio.digital.DigitalOutput;
import com.pi4j.io.gpio.digital.DigitalOutputConfig;
import com.pi4j.io.gpio.digital.DigitalOutputConfigBuilder;
import com.pi4j.io.gpio.digital.DigitalState;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * GPIO Out: sets a line high or low for each Modcron message. The line is claimed at start, at its
 * initial level, and let go at stop, at its level at stop. If setting it fails because the device
 * has gone, the line is let go and the next Modcron message opens it again.
 */
@NodeType(
    id = "gpio-out",
    name = "GPIO Out",
    category = "hardware",
    icon = "bulb",
    description =
        "Sets a GPIO line high (3.3 V) or low (0 V) for each Modcron message: an LED, a relay"
            + " board, a signal to another board. The level comes from the Modcron message (true or"
            + " false, 1 or 0, \"high\" or \"low\", \"on\" or \"off\") or is fixed in the node, or"
            + " the node toggles the line. The line takes its initial level when the node starts"
            + " and its level at stop when the node stops (or is left as it is). The Modcron"
            + " message goes on by 'out', unchanged unless a result path is set, where {line,"
            + " level} is written (the level read back from the line). The line is held by this"
            + " node while it runs: a second node on the same line refuses to start, naming this"
            + " one. When the chip is not there, the server may not open it, or another program or"
            + " a kernel driver holds the line, the node raises its alarm saying so, and each"
            + " Modcron message tries again and goes to the error output with the same words until"
            + " the line can be set. A level that is not one of these also sends the Modcron"
            + " message to the error output. Not safe to simulate: when simulated it says what it"
            + " would set and leaves the line alone.")
public class GpioOut implements ProcessNode<GpioOut.Config> {

  static final String FROM_MESSAGE = "from the Modcron message";
  static final String HIGH = "high";
  static final String LOW = "low";
  static final String TOGGLE = "toggle";
  static final String LEAVE = "leave as it is";

  public record Config(
      @Field(
              label = "Chip",
              kind = FieldKind.SERVICE,
              serviceType = "gpio-chip",
              required = true,
              help = Help.CHIP)
          String chip,
      @Field(label = "Line", required = true, help = Header.LINE_HELP) Integer line,
      @Field(
              label = "Level",
              kind = FieldKind.SELECT,
              options = {FROM_MESSAGE, HIGH, LOW, TOGGLE},
              defaultValue = "\"" + FROM_MESSAGE + "\"",
              help =
                  "What to set for each Modcron message: the level found at the level path, always"
                      + " high, always low, or toggle (high if it is low, low if it is high).")
          String level,
      @Field(
              label = "Level path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              showWhen = "level=" + FROM_MESSAGE,
              help =
                  "Where in the Modcron message the level is: true, 1, \"high\" or \"on\" for high;"
                      + " false, 0, \"low\" or \"off\" for low (text in any case). Anything else,"
                      + " or nothing there, sends the Modcron message to the error output.")
          String levelPath,
      @Field(
              label = "Initial level",
              kind = FieldKind.SELECT,
              options = {LOW, HIGH},
              defaultValue = "\"" + LOW + "\"",
              help =
                  "The line's level from the moment the node starts, before any Modcron message"
                      + " (also after a restart or a deploy).")
          String initial,
      @Field(
              label = "Level at stop",
              kind = FieldKind.SELECT,
              options = {LOW, HIGH, LEAVE},
              defaultValue = "\"" + LOW + "\"",
              help =
                  "The line's level when the node stops (a deploy, a stop of the server, the node"
                      + " disabled): low, high, or leave as it is. Then the line is let go; on a"
                      + " Raspberry Pi it keeps that level until something else sets it.")
          String atStop,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              help =
                  "Where to write {line, level} (level 1 or 0, read back from the line) in the"
                      + " Modcron message that goes on. Empty: the Modcron message goes on"
                      + " unchanged.")
          String resultPath) {}

  private volatile Claim claim;
  private volatile DigitalOutput output;

  @Override
  public void start(NodeHost<Config> host) throws Exception {
    if (host.simulating()) return; // a simulated node leaves the line alone
    try {
      open(host);
      host.log().info("Holding " + claim.what() + ".");
    } catch (ClaimRefused | ChipRefused mistake) {
      host.log().error(mistake.getMessage() + " Not starting.");
      throw mistake; // waiting does not mend these: the node refuses to start
    } catch (NodeError | RuntimeException notNow) {
      // the chip may come: the alarm says why, and each Modcron message tries again
      String why =
          notNow instanceof NodeError
              ? notNow.getMessage()
              : Errno.words(notNow, "open", "the line");
      letGo();
      host.alarm("Line " + host.config().line() + " is not set: " + why);
      host.log().warn(why + " Each Modcron message tries again.");
    }
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    String mode = c.level() == null ? FROM_MESSAGE : c.level();
    Boolean wanted =
        switch (mode) {
          case HIGH -> Boolean.TRUE;
          case LOW -> Boolean.FALSE;
          case TOGGLE -> null;
          default -> levelIn(in, c.levelPath());
        };
    if (host.simulating()) {
      host.log()
          .info(
              "Simulated: would "
                  + (wanted == null ? "toggle" : "set " + (wanted ? HIGH : LOW))
                  + " "
                  + Header.describe(c.line())
                  + "; the line was left alone.");
      return Outputs.to("out", in);
    }
    if (output == null) {
      try {
        open(host); // not open yet, or let go after a failure: open it again
      } catch (NodeError e) {
        host.alarm("Line " + c.line() + " is not set: " + e.getMessage());
        throw e;
      }
      host.clearAlarm();
    }
    DigitalOutput out = output;
    boolean high;
    try {
      high = wanted != null ? wanted : out.state() != DigitalState.HIGH;
      out.state(high ? DigitalState.HIGH : DigitalState.LOW);
    } catch (RuntimeException e) {
      String what = claim == null ? Header.describe(c.line()) : claim.what();
      letGo();
      String words = Errno.words(e, "set", what);
      host.alarm("Line " + c.line() + " is not set: " + words);
      throw new NodeError(words, e);
    }
    if (c.resultPath() == null || c.resultPath().isBlank()) return Outputs.to("out", in);
    ObjectNode result = host.json().objectNode();
    result.put("line", c.line());
    try {
      result.put("level", out.state() == DigitalState.HIGH ? 1 : 0);
    } catch (RuntimeException e) {
      result.put("level", high ? 1 : 0);
    }
    try {
      return Outputs.to("out", Path.parse(c.resultPath()).write(in, result));
    } catch (IllegalArgumentException e) {
      throw new NodeError(
          "Could not write the result at " + c.resultPath() + ": " + e.getMessage(), e);
    }
  }

  @Override
  public void stop(NodeHost<Config> host) {
    letGo();
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    Help.checkLine("line", c.line(), problems);
    if (FROM_MESSAGE.equals(c.level() == null ? FROM_MESSAGE : c.level())) {
      String p = c.levelPath() == null || c.levelPath().isBlank() ? "payload" : c.levelPath();
      if (!Path.isValid(p)) problems.add(Problem.error("levelPath", "Not a path: " + p));
    }
    if (c.resultPath() != null && !c.resultPath().isBlank() && !Path.isValid(c.resultPath())) {
      problems.add(Problem.error("resultPath", "Not a path: " + c.resultPath()));
    }
    return problems;
  }

  private void open(NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    int line = c.line();
    GpioChip chip = Help.chip(host, c.chip());
    Claim held =
        Devices.claim(chip.asDevice(), Integer.toString(line), Header.describe(line), host.node());
    try {
      DigitalOutputConfigBuilder b =
          DigitalOutputConfig.newBuilder(held.context())
              .id(held.ioId())
              .bcm(line)
              .initial(HIGH.equals(c.initial()) ? DigitalState.HIGH : DigitalState.LOW);
      String stop = c.atStop() == null ? LOW : c.atStop();
      if (!stop.equals(LEAVE)) b.shutdown(stop.equals(HIGH) ? DigitalState.HIGH : DigitalState.LOW);
      DigitalOutputConfig config = b.bus(chip.number()).build();
      DigitalOutput made = held.hold(held.context().dout().create(config));
      claim = held;
      output = made;
    } catch (RuntimeException e) {
      held.close();
      throw new NodeError(Errno.words(e, "open", held.what()), e);
    }
  }

  private void letGo() {
    Claim c = claim;
    claim = null;
    output = null;
    if (c != null) c.close();
  }

  /**
   * The level at a path of the Modcron message, refused in words if there is none or it is not one.
   */
  static boolean levelIn(Message in, String path) throws NodeError {
    String p = path == null || path.isBlank() ? "payload" : path;
    JsonNode v;
    try {
      v = Path.parse(p).read(in);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Not a path: " + p, e);
    }
    if (v == null || v.isNull() || v.isMissingNode()) {
      throw new NodeError(
          "No level at " + p + ": expected true or false, 1 or 0, \"high\" or \"low\".");
    }
    if (v.isBoolean()) return v.booleanValue();
    if (v.isIntegralNumber() && (v.longValue() == 0 || v.longValue() == 1))
      return v.longValue() == 1;
    if (v.isString()) {
      switch (v.stringValue().strip().toLowerCase(Locale.ROOT)) {
        case "high", "on", "true", "1" -> {
          return true;
        }
        case "low", "off", "false", "0" -> {
          return false;
        }
        default -> {}
      }
    }
    String shown = v.toString();
    if (shown.length() > 60) shown = shown.substring(0, 57) + "...";
    throw new NodeError(
        "Not a level at "
            + p
            + ": "
            + shown
            + ". Expected true or false, 1 or 0, \"high\" or \"low\", \"on\" or \"off\".");
  }
}
