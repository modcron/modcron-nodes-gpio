// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.pwm;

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
import com.modcron.nodes.gpio.ChipRefused;
import com.modcron.nodes.gpio.GpioChip;
import com.modcron.nodes.gpio.Header;
import com.modcron.nodes.gpio.Help;
import com.modcron.nodes.gpio.device.Claim;
import com.modcron.nodes.gpio.device.ClaimRefused;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.Errno;
import com.pi4j.io.gpio.digital.DigitalOutput;
import com.pi4j.io.gpio.digital.DigitalOutputConfig;
import com.pi4j.io.gpio.digital.DigitalState;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;

/**
 * PWM Out: software PWM on a GPIO line, at a fixed frequency, with the duty from each Modcron
 * message or fixed. The line is claimed at start (one node per line, as GPIO Out) and let go at
 * stop, at its level at stop.
 */
@NodeType(
    id = "pwm-out",
    name = "PWM Out",
    category = "hardware",
    icon = "wave-square",
    description =
        "Runs pulse width modulation on a GPIO line: high for the duty's share of each period, low"
            + " for the rest, to dim an LED, set a fan's or a motor driver's speed, sound a buzzer"
            + " or drive a hobby servo (50 Hz). The duty, 0 to 100 %, comes from each Modcron"
            + " message or is fixed in the node; the Modcron message goes on by 'out' unchanged."
            + " The PWM is done by the plugin in software, at 0.1 Hz to 1000 Hz: a level change can"
            + " come about 0.1 ms late on an idle Raspberry Pi and more when it is busy, so the"
            + " duty is close at 100 Hz and rough at 1000 Hz; not for signals whose timing matters."
            + " The line is held by this node while it runs: a second node on the same line"
            + " refuses to start, naming this one. When the chip is not there or the server may"
            + " not open it, the node raises its alarm and each Modcron message tries again. A"
            + " duty that is not a number from 0 to 100 sends the Modcron message to the error"
            + " output. Not safe to simulate: simulated, it says what it would run and leaves the"
            + " line alone.")
public class PwmOut implements ProcessNode<PwmOut.Config> {

  static final String FROM_MESSAGE = "from the Modcron message";
  static final String FIXED = "fixed";
  static final String LOW = "low";
  static final String HIGH = "high";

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
              label = "Frequency (Hz)",
              defaultValue = "100",
              help =
                  "Periods per second, from 0.1 to 1000. 50 for a hobby servo; 100 to 500 for an"
                      + " LED or a fan. Above 100 Hz the duty gets rougher: a level change can come"
                      + " about 0.1 ms late.")
          Double frequency,
      @Field(
              label = "Duty",
              kind = FieldKind.SELECT,
              options = {FROM_MESSAGE, FIXED},
              defaultValue = "\"" + FROM_MESSAGE + "\"",
              help =
                  "The duty from each Modcron message (the line is low until the first one), or"
                      + " fixed in the node from the start.")
          String duty,
      @Field(
              label = "Duty path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              showWhen = "duty=" + FROM_MESSAGE,
              help =
                  "Where in the Modcron message the duty is: a number of percent, 0 to 100 (0 holds"
                      + " the line low, 100 high). Anything else sends the Modcron message to the"
                      + " error output.")
          String dutyPath,
      @Field(
              label = "Fixed duty (%)",
              defaultValue = "50",
              showWhen = "duty=" + FIXED,
              help = "The duty, 0 to 100 %, from the moment the node starts.")
          Double fixedDuty,
      @Field(
              label = "Level at stop",
              kind = FieldKind.SELECT,
              options = {LOW, HIGH},
              defaultValue = "\"" + LOW + "\"",
              help =
                  "The line's level when the node stops (a deploy, a stop of the server, the node"
                      + " disabled); then the line is let go.")
          String atStop) {}

  private final Object lock = new Object();
  private Claim claim;
  private SoftwarePwm pwm;
  private volatile String failure; // words of the last failure on the PWM thread, until reopened

  @Override
  public void start(NodeHost<Config> host) throws Exception {
    if (host.simulating()) return; // a simulated node leaves the line alone
    try {
      open(host);
      Config c = host.config();
      host.log()
          .info(
              "Holding "
                  + claim.what()
                  + " for PWM at "
                  + number(hertz(c))
                  + " Hz"
                  + (FIXED.equals(c.duty()) ? ", " + percent(fixedDuty(c)) + " duty." : "."));
    } catch (ClaimRefused | ChipRefused mistake) {
      host.log().error(mistake.getMessage() + " Not starting.");
      throw mistake; // waiting does not mend these: the node refuses to start
    } catch (NodeError | RuntimeException notNow) {
      String why =
          notNow instanceof NodeError
              ? notNow.getMessage()
              : Errno.words(notNow, "open", Header.describe(host.config().line()));
      host.alarm("Line " + host.config().line() + " is not running PWM: " + why);
      host.log().warn(why + " Each Modcron message tries again.");
    }
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    double duty = FIXED.equals(c.duty()) ? fixedDuty(c) : dutyIn(in, c.dutyPath());
    if (host.simulating()) {
      host.log()
          .info(
              "Simulated: would run "
                  + Header.describe(c.line())
                  + " at "
                  + number(hertz(c))
                  + " Hz, "
                  + percent(duty)
                  + " duty; the line was left alone.");
      return Outputs.to("out", in);
    }
    synchronized (lock) {
      if (pwm == null) {
        try {
          open(host);
        } catch (NodeError e) {
          host.alarm("Line " + c.line() + " is not running PWM: " + e.getMessage());
          throw e;
        }
        host.clearAlarm();
      }
      pwm.set(hertz(c), duty);
    }
    return Outputs.to("out", in);
  }

  @Override
  public void stop(NodeHost<Config> host) {
    letGo();
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    Help.checkLine("line", c.line(), problems);
    double f = hertz(c);
    if (!(f >= SoftwarePwm.MIN_HERTZ && f <= SoftwarePwm.MAX_HERTZ)) {
      problems.add(
          Problem.error(
              "frequency",
              "A frequency from 0.1 Hz to 1000 Hz: software PWM is not exact enough above"
                  + " 1000 Hz."));
    }
    if (FIXED.equals(c.duty())) {
      double d = fixedDuty(c);
      if (!(d >= 0 && d <= 100)) {
        problems.add(Problem.error("fixedDuty", "A duty is 0 to 100 %."));
      }
    } else {
      String p = c.dutyPath() == null || c.dutyPath().isBlank() ? "payload" : c.dutyPath();
      if (!Path.isValid(p)) problems.add(Problem.error("dutyPath", "Not a path: " + p));
    }
    return problems;
  }

  /** Claims the line, makes the output (low) and starts the PWM thread; at the fixed duty if any. */
  private void open(NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    int line = c.line();
    GpioChip chip = Help.chip(host, c.chip());
    Claim held =
        Devices.claim(chip.asDevice(), Integer.toString(line), Header.describe(line), host.node());
    DigitalOutput out;
    try {
      DigitalOutputConfig config =
          DigitalOutputConfig.newBuilder(held.context())
              .id(held.ioId())
              .bcm(line)
              .initial(DigitalState.LOW)
              .shutdown(HIGH.equals(c.atStop()) ? DigitalState.HIGH : DigitalState.LOW)
              .bus(chip.number())
              .build();
      out = held.hold(held.context().dout().create(config));
    } catch (RuntimeException e) {
      held.close();
      throw new NodeError(Errno.words(e, "open", held.what()), e);
    }
    String what = held.what();
    SoftwarePwm made =
        new SoftwarePwm(
            out,
            "modcron-pwm-" + line,
            e -> {
              // on the PWM thread: the line could not be set; let go, and say so
              String words = Errno.words(e, "set", what);
              failure = words;
              letGoAfterFailure();
              host.alarm("Line " + line + " is not running PWM: " + words);
              host.log().warn(words + " The next Modcron message tries again.");
            });
    synchronized (lock) {
      claim = held;
      pwm = made;
      failure = null;
    }
    if (FIXED.equals(c.duty())) made.set(hertz(c), fixedDuty(c));
  }

  private void letGo() {
    Claim c;
    SoftwarePwm p;
    synchronized (lock) {
      c = claim;
      p = pwm;
      claim = null;
      pwm = null;
    }
    if (p != null) p.close();
    if (c != null) c.close(); // the output's level at stop, then the line is let go
  }

  private void letGoAfterFailure() {
    Claim c;
    synchronized (lock) {
      c = claim;
      claim = null;
      pwm = null; // the thread is ending by itself
    }
    if (c != null) c.close();
  }

  /** The words of the last failure on the PWM thread, or null: for tests. */
  String failure() {
    return failure;
  }

  /** The PWM running now, or null: for tests. */
  SoftwarePwm pwm() {
    synchronized (lock) {
      return pwm;
    }
  }

  static double hertz(Config c) {
    return c.frequency() == null ? 100 : c.frequency();
  }

  static double fixedDuty(Config c) {
    return c.fixedDuty() == null ? 50 : c.fixedDuty();
  }

  /** The duty at a path of the Modcron message, refused in words if there is none. */
  static double dutyIn(Message in, String path) throws NodeError {
    String p = path == null || path.isBlank() ? "payload" : path;
    JsonNode v;
    try {
      v = Path.parse(p).read(in);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Not a path: " + p, e);
    }
    if (v == null || v.isNull() || v.isMissingNode()) {
      throw new NodeError("No duty at " + p + ": expected a number of percent, 0 to 100.");
    }
    double d;
    if (v.isNumber()) {
      d = v.doubleValue();
    } else if (v.isString()) {
      String t = v.stringValue().strip();
      if (t.endsWith("%")) t = t.substring(0, t.length() - 1).strip();
      try {
        d = Double.parseDouble(t);
      } catch (NumberFormatException e) {
        d = Double.NaN;
      }
    } else {
      d = Double.NaN;
    }
    if (!(d >= 0 && d <= 100)) {
      String shown = v.toString();
      if (shown.length() > 40) shown = shown.substring(0, 37) + "...";
      throw new NodeError(
          "Not a duty at " + p + ": " + shown + ". Expected a number of percent, 0 to 100.");
    }
    return d;
  }

  static String percent(double d) {
    return number(d) + " %";
  }

  /** 50, 0.5 or 12.25: no ".0" for a whole number. */
  static String number(double d) {
    if (d == Math.rint(d)) return String.valueOf((long) d);
    return String.format(Locale.ROOT, "%.2f", d).replaceAll("0+$", "");
  }
}
