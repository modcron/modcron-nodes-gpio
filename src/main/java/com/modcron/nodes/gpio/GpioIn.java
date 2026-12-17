// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.NodeError;
import com.modcron.node.NodeType;
import com.modcron.node.Problem;
import com.modcron.node.Registration;
import com.modcron.node.TriggerDisabled;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import com.modcron.nodes.gpio.device.Claim;
import com.modcron.nodes.gpio.device.ClaimRefused;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.Errno;
import com.pi4j.io.gpio.digital.DigitalInput;
import com.pi4j.io.gpio.digital.DigitalInputConfig;
import com.pi4j.io.gpio.digital.DigitalState;
import com.pi4j.io.gpio.digital.PullResistance;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * GPIO In: one Modcron message per edge of a line. The line is claimed at start (one node per line)
 * and let go at stop. While it runs, a check every {@link #CHECK} reads the line: if the device has
 * gone, the node raises its alarm and opens the line again with a growing wait, and says so when it
 * is back.
 */
@NodeType(
    id = "gpio-in",
    name = "GPIO In",
    category = "hardware",
    icon = "plug-connected",
    takesOutsideInput = true,
    description =
        "Sends a Modcron message each time a GPIO line changes level: a button pressed, a sensor"
            + " switching, a signal from another board. Each Modcron message is {line, level (1"
            + " high or 0 low), edge (rising, falling, or initial for the level at start), at (when"
            + " the edge was seen, ISO time), chip}. Choose which edges to send, the line's pull"
            + " resistor, and a debounce time for buttons and switches, which bounce. The line is"
            + " held by this node while it runs: a second node on the same line refuses to start,"
            + " naming this one. When the chip is not there, the server may not open it, or another"
            + " program or a kernel driver holds the line, the node raises its alarm saying so and"
            + " keeps trying to open the line, every few seconds and then once a minute; so too if"
            + " the chip goes away while it runs. Edges that come faster than the flow takes them"
            + " (thousands a second) are left out, counted and reported in the node log and its"
            + " alarm, never held. A trigger has no error output.")
public class GpioIn implements TriggerNode<GpioIn.Config> {

  static final String BOTH = "both";
  static final String RISING = "rising";
  static final String FALLING = "falling";

  static final String PULL_NONE = "none";
  static final String PULL_UP = "up";
  static final String PULL_DOWN = "down";

  static final int MAX_DEBOUNCE_MS = 10_000;

  /** How often the node reads the line to see that the chip is still there. */
  static final Duration CHECK = Duration.ofSeconds(2);

  /** Checks to wait between tries to open the line again: 2 s doubling to a minute. */
  private static final int[] RETRY_CHECKS = {1, 2, 4, 8, 15, 30};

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
              label = "Edges",
              kind = FieldKind.SELECT,
              options = {BOTH, RISING, FALLING},
              defaultValue = "\"" + BOTH + "\"",
              help =
                  "Which changes send a Modcron message: both, rising (low to high) or falling"
                      + " (high to low). A button wired to ground with the pull resistor up gives"
                      + " falling when pressed and rising when let go.")
          String edges,
      @Field(
              label = "Pull resistor",
              kind = FieldKind.SELECT,
              options = {PULL_NONE, PULL_UP, PULL_DOWN},
              defaultValue = "\"" + PULL_NONE + "\"",
              help =
                  "The chip's own resistor on the line, so it has a level when nothing drives it:"
                      + " up (to 3.3 V: a button to ground reads 1 until pressed), down (to ground:"
                      + " a button to 3.3 V reads 0 until pressed), or none (the circuit has its"
                      + " own). Lines 2 and 3 of a Raspberry Pi have fixed pull-ups.")
          String pull,
      @Field(
              label = "Debounce (ms)",
              kind = FieldKind.NUMBER,
              defaultValue = "0",
              help =
                  "How long, in milliseconds, a new level must hold before it is sent: 0 sends"
                      + " every edge. A button or switch bounces for a few milliseconds when it"
                      + " moves; 20 to 50 is usual for one. A level that holds for less is not"
                      + " sent. At most 10,000.")
          Integer debounceMs,
      @Field(
              label = "Send the level at start",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              help =
                  "Also send the line's level once when the node starts (and when it opens the line"
                      + " again after the chip came back), with edge initial.")
          Boolean sendInitial) {}

  private TriggerHost<Config> host;
  private Registration check;
  private volatile Listening listening;
  private Boolean levelBefore;
  private int retryIn;
  private int failures;
  private String lastWhy;
  private long leftOutTotal;
  private int quietChecks;
  private volatile boolean stopped;

  /** The line as it is held: the claim, its Pi4J input and the feed to the flow. */
  private record Listening(Claim claim, DigitalInput input, EdgeFeed feed) {
    void close() {
      feed.close();
      claim.close();
    }
  }

  @Override
  public void start(TriggerHost<Config> host) throws Exception {
    this.host = host;
    Config c = host.config();
    GpioChip chip;
    try {
      chip = Help.chip(host, c.chip());
      listening = open(host, chip, Boolean.TRUE.equals(c.sendInitial()), null);
      host.log().info("Listening to " + listening.claim.what() + ".");
    } catch (TriggerDisabled stopping) {
      throw stopping; // the engine is stopping this node: not a reason to raise the alarm
    } catch (ClaimRefused | ChipRefused mistake) {
      host.log().error(mistake.getMessage() + " Not starting.");
      throw mistake; // waiting does not mend these: the node refuses to start
    } catch (NodeError | RuntimeException notNow) {
      // the chip may come: the alarm says why, and it tries again; never a start crash without
      // words
      notOpen(
          notNow instanceof NodeError
              ? notNow.getMessage()
              : Errno.words(notNow, "open", "the line"));
    }
    check = host.schedule().every(CHECK, run -> check());
  }

  @Override
  public void stop(TriggerHost<Config> host) {
    stopped = true;
    if (check != null) check.close();
    Listening l = listening;
    listening = null;
    if (l != null) l.close();
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    Help.checkLine("line", c.line(), problems);
    int ms = c.debounceMs() == null ? 0 : c.debounceMs();
    if (ms < 0 || ms > MAX_DEBOUNCE_MS) {
      problems.add(Problem.error("debounceMs", "The debounce time is 0 to 10,000 milliseconds."));
    }
    return problems;
  }

  /** Claims the line, makes the input and starts the feed; in words if any of it fails. */
  private static Listening open(
      TriggerHost<Config> host, GpioChip chip, boolean sendInitial, Boolean levelBefore)
      throws NodeError {
    Config c = host.config();
    int line = c.line();
    Claim claim =
        Devices.claim(chip.asDevice(), Integer.toString(line), Header.describe(line), host.node());
    EdgeFeed feed = null;
    try {
      feed = new EdgeFeed(host, line, chip.path(), edges(c), debounce(c));
      DigitalInputConfig config =
          DigitalInputConfig.newBuilder(claim.context())
              .id(claim.ioId())
              .bcm(line)
              .pull(pull(c))
              .debounce(0L) // the feed debounces: one rule on every chip
              .bus(chip.number())
              .build();
      DigitalInput input = claim.hold(claim.context().din().create(config));
      EdgeFeed f = feed;
      input.addListener(e -> f.edge(e.state() == DigitalState.HIGH));
      feed.start();
      // opened again after the chip came back: a change while it was away is sent as an edge
      if (levelBefore != null) feed.initial(levelBefore, false);
      feed.initial(input.state() == DigitalState.HIGH, sendInitial);
      return new Listening(claim, input, feed);
    } catch (RuntimeException e) {
      if (feed != null) feed.close();
      claim.close();
      throw new NodeError(Errno.words(e, "listen to", claim.what()), e);
    }
  }

  /** Every {@link #CHECK}: is the chip still there, were edges left out, is a lost line back. */
  private void check() {
    if (stopped) return;
    Listening l = listening;
    if (l != null) {
      reportLeftOut(l.feed);
      try {
        l.input.state();
      } catch (RuntimeException e) {
        lost(l, e);
      }
      return;
    }
    if (--retryIn > 0) return;
    try {
      Listening back =
          open(
              host,
              Help.chip(host, host.config().chip()),
              Boolean.TRUE.equals(host.config().sendInitial()),
              levelBefore);
      if (stopped) {
        back.close();
        return;
      }
      listening = back;
      failures = 0;
      lastWhy = null;
      host.clearAlarm();
      host.log().info("Listening to " + back.claim.what() + " again.");
    } catch (TriggerDisabled stopping) {
      // the node is stopping: nothing to say, nothing to try again
    } catch (NodeError | RuntimeException e) {
      notOpen(e instanceof NodeError ? e.getMessage() : Errno.words(e, "open", "the line"));
    }
  }

  /** The line could not be opened: the alarm says why, and the next try waits longer. */
  private void notOpen(String why) {
    failures++;
    retryIn = RETRY_CHECKS[Math.min(failures, RETRY_CHECKS.length - 1)];
    try {
      host.alarm("Line " + host.config().line() + " is not being listened to: " + why);
      if (!why.equals(lastWhy) || failures % 10 == 0) host.log().warn(why + " Trying again.");
      lastWhy = why;
    } catch (TriggerDisabled stopping) {
      // the node is stopping
    }
  }

  private void lost(Listening l, RuntimeException e) {
    listening = null;
    levelBefore = l.feed.lastSeen();
    String why = Errno.words(e, "read", l.claim.what());
    try {
      l.close();
    } catch (RuntimeException ignored) {
      // the device has gone; there is nothing left to close
    }
    failures = 0;
    retryIn = RETRY_CHECKS[0];
    try {
      host.alarm("Line " + l.claim.what() + " was lost: " + why + " Trying to open it again.");
      host.log().warn(why + " Trying to open it again every few seconds.");
    } catch (TriggerDisabled stopping) {
      // the node is stopping
    }
  }

  private void reportLeftOut(EdgeFeed feed) {
    long n = feed.takeLeftOut();
    if (n > 0) {
      leftOutTotal += n;
      quietChecks = 0;
      String words =
          n
              + " edges of line "
              + host.config().line()
              + " were left out: they came faster than the flow took them ("
              + leftOutTotal
              + " since the node started).";
      host.log().warn(words);
      host.alarm(words);
    } else if (leftOutTotal > 0 && ++quietChecks == 15) {
      host.clearAlarm(); // half a minute without one
    }
  }

  static String edges(Config c) {
    return c.edges() == null || c.edges().isBlank() ? BOTH : c.edges();
  }

  static long debounce(Config c) {
    return c.debounceMs() == null ? 0 : Math.max(0, Math.min(MAX_DEBOUNCE_MS, c.debounceMs()));
  }

  static PullResistance pull(Config c) {
    String p = c.pull() == null ? PULL_NONE : c.pull();
    return switch (p) {
      case PULL_UP -> PullResistance.PULL_UP;
      case PULL_DOWN -> PullResistance.PULL_DOWN;
      default -> PullResistance.OFF;
    };
  }
}
