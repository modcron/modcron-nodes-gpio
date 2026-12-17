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
import com.modcron.nodes.gpio.bus.Bytes;
import com.modcron.nodes.gpio.device.Claim;
import com.modcron.nodes.gpio.device.ClaimRefused;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.Errno;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;
import tools.jackson.databind.node.ObjectNode;

/**
 * Shift Out: clocks the bytes of each Modcron message out bit by bit on a data line and a clock
 * line, in one go. The lines are taken once, at start, in one line request, and held for the node's
 * life; they rest at their idle levels between frames and, as GPIO Out's level at stop, keep
 * driving them after the node stops.
 */
@NodeType(
    id = "shift-out",
    name = "Shift Out",
    category = "hardware",
    icon = "binary",
    oneWorker = true,
    description =
        "Clocks the bytes of each Modcron message out bit by bit on a data line and a clock line,"
            + " all in one go: LED strips such as APA102 (Blinkt!, DotStar), shift registers such as"
            + " the 74HC595, and other chips wired to lines that are not the SPI pins (software SPI,"
            + " write only). The bytes to send come from the Modcron message (an array of numbers 0"
            + " to 255 or hex text), from one of its attachments, or are fixed in the node, and are"
            + " sent as one frame: at most "
            + ShiftOut.MAX_BYTES
            + " bytes, taking at most "
            + "10 seconds at the bit rate set (a frame that would take longer is refused before"
            + " anything is clocked). An optional latch line gives one pulse after the last bit."
            + " The lines are taken when the node starts, all in one request, and held while it"
            + " runs: the clock at its idle level, the data low, the latch at rest; between frames"
            + " and after the node stops they keep those levels. Frames go one at a time. The"
            + " Modcron message goes on by 'out' with what was done written at the result path:"
            + " {sent (bytes), bits, milliseconds, hertz (the rate reached)}. When the bytes are"
            + " not bytes the Modcron message goes to the error output saying so. When the chip is"
            + " not there, the server may not open it, or another program or a kernel driver holds"
            + " a line, the node raises its alarm saying so, and each Modcron message tries to take them"
            + " again (the first one after the cause is gone takes them) and goes to the error"
            + " output with the same words until it can."
            + " Not safe to simulate: simulated, it sends nothing and says what it would send.")
public class ShiftOut implements ProcessNode<ShiftOut.Config> {

  /** The most bytes in one frame, as SPI Transfer's. */
  static final int MAX_BYTES = 4096;

  static final int DEFAULT_HERTZ = 20_000;
  static final int MAX_HERTZ = 1_000_000;

  static final String MOST_FIRST = "most significant bit first";
  static final String LEAST_FIRST = "least significant bit first";
  static final String IDLE_LOW = "low";
  static final String IDLE_HIGH = "high";
  static final String PULSE_HIGH = "high";
  static final String PULSE_LOW = "low";

  public record Config(
      @Field(
              label = "Chip",
              kind = FieldKind.SERVICE,
              serviceType = "gpio-chip",
              required = true,
              help = Help.CHIP)
          String chip,
      @Field(
              label = "Data line",
              required = true,
              help = "The line the bits go out on (to the chip's data input). " + Header.LINE_HELP)
          Integer dataLine,
      @Field(
              label = "Clock line",
              required = true,
              help =
                  "The line that clocks them (to the chip's clock input). Not the data line. "
                      + Header.LINE_HELP)
          Integer clockLine,
      @Field(
              label = "Latch line",
              help =
                  "Optional. A line that gives one pulse after the last bit, for chips that show"
                      + " what was shifted in only then, such as the 74HC595 (its RCLK). It rests"
                      + " at the opposite level of the pulse and pulses for half a bit period."
                      + " Leave empty for chips that need none (APA102). "
                      + Header.LINE_HELP)
          Integer latchLine,
      @Field(
              label = "Latch pulse",
              kind = FieldKind.SELECT,
              options = {PULSE_HIGH, PULSE_LOW},
              defaultValue = "\"" + PULSE_HIGH + "\"",
              help =
                  "Used with a latch line: high (the latch rests low and pulses high, the usual"
                      + " case) or low (it rests high and pulses low).")
          String latchPulse,
      @Field(
              label = "Bit order",
              kind = FieldKind.SELECT,
              options = {MOST_FIRST, LEAST_FIRST},
              defaultValue = "\"" + MOST_FIRST + "\"",
              help =
                  "Which bit of each byte goes out first. Most chips (APA102, 74HC595) take the"
                      + " most significant bit first.")
          String bitOrder,
      @Field(
              label = "Clock idle level",
              kind = FieldKind.SELECT,
              options = {IDLE_LOW, IDLE_HIGH},
              defaultValue = "\"" + IDLE_LOW + "\"",
              help =
                  "Where the clock rests. The data is set while the clock is at rest and the chip"
                      + " reads it on the edge away from rest. Low is SPI mode 0 (APA102, 74HC595,"
                      + " WS2801); high is SPI mode 2 or 3.")
          String clockIdle,
      @Field(
              label = "Bit rate (Hz)",
              defaultValue = "" + DEFAULT_HERTZ,
              help =
                  "The highest rate the bits are clocked at, 1 Hz to 1,000,000 Hz (20,000 is the"
                      + " default). The real rate is lower at the top: every level change is a call"
                      + " into the kernel, a few microseconds on a Raspberry Pi. The node's result"
                      + " says the rate reached. A frame may take at most 10 seconds at this rate."
                      + " If a strip lights only partly or shows wrong colours, lower the bit rate.")
          Integer bitRate,
      @Field(
              label = "Bytes from",
              kind = FieldKind.SELECT,
              options = {Bytes.FROM_MESSAGE, Bytes.FROM_ATTACHMENT, Bytes.FIXED},
              defaultValue = "\"" + Bytes.FROM_MESSAGE + "\"",
              help =
                  Bytes.SOURCE_HELP
                      + " At most "
                      + MAX_BYTES
                      + " bytes in one frame, one frame for each Modcron message.")
          String source,
      @Field(
              label = "Data path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              showWhen = "source=" + Bytes.FROM_MESSAGE,
              help = "Where in the Modcron message the bytes to send are.")
          String dataPath,
      @Field(
              label = "Attachment",
              defaultValue = "\"frame\"",
              showWhen = "source=" + Bytes.FROM_ATTACHMENT,
              help = "The name of the attachment whose bytes are sent.")
          String attachment,
      @Field(
              label = "Bytes",
              showWhen = "source=" + Bytes.FIXED,
              help = "The bytes to send, in hex: \"00 00 00 00 ff ff ff ff\".")
          String bytes,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              help =
                  "Where in the Modcron message what was done is written: {sent, bits,"
                      + " milliseconds, hertz}, the bytes sent, the time the frame took and the bit"
                      + " rate reached. Empty: the Modcron message goes on unchanged.")
          String resultPath) {}

  private final ReentrantLock frame = new ReentrantLock(true);
  private volatile boolean stopping;
  private volatile Claims claims;
  private volatile LineSet lines;

  /** The claims of the lines, in the order data, clock, latch. */
  private record Claims(List<Claim> held) {
    void close() {
      for (int i = held.size() - 1; i >= 0; i--) held.get(i).close();
    }
  }

  @Override
  public void start(NodeHost<Config> host) throws Exception {
    stopping = false;
    if (host.simulating()) return; // a simulated node leaves the lines alone
    try {
      open(host);
      host.log().info("Holding " + what(host.config(), chipPath(host)) + ".");
    } catch (Mistake | ClaimRefused | ChipRefused mistake) {
      host.log().error(mistake.getMessage() + " Not starting.");
      throw mistake; // waiting does not mend these: the node refuses to start
    } catch (NodeError | RuntimeException notNow) {
      // the chip may come: the alarm says why, and each Modcron message tries again
      String why =
          notNow instanceof NodeError
              ? notNow.getMessage()
              : Errno.words(notNow, "open", "the lines");
      letGo();
      host.alarm(notTaken(host, why));
      host.log().warn(why + " The next Modcron message takes the lines again.");
    }
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    Shifter.Settings s = settings(c);
    byte[] bytes = Bytes.toSend(in, c.source(), where(c), MAX_BYTES, "frame");
    if (bytes.length == 0) {
      throw new NodeError("Nothing to send: a frame takes 1 byte or more.");
    }
    double seconds = s.seconds(bytes.length);
    if (seconds > Shifter.MAX_SECONDS) {
      throw new NodeError(
          bytes.length
              + " bytes at "
              + s.hertz()
              + " Hz would take "
              + duration(seconds)
              + "; at most "
              + (int) Shifter.MAX_SECONDS
              + " seconds per Modcron message. Raise the bit rate or send fewer bytes.");
    }
    if (host.simulating()) {
      host.log()
          .info(
              "Simulated: would send "
                  + Bytes.shortHex(bytes)
                  + " on "
                  + what(c, chipPath(host))
                  + " at up to "
                  + s.hertz()
                  + " Hz; the lines were left alone.");
      return Outputs.to("out", in);
    }
    Shifter.Done done;
    frame.lock();
    try {
      if (stopping) throw new NodeError("The node is stopping: nothing was sent.");
      if (lines == null) {
        try {
          open(host); // not open yet, or let go after a failure: take the lines again
        } catch (NodeError e) {
          host.alarm(notTaken(host, e.getMessage()));
          throw e;
        }
        host.clearAlarm();
        host.log().info("Holding " + what(c, chipPath(host)) + ".");
      }
      LineSet set = lines;
      try {
        done = new Shifter(set, s, new Shifter.RealPacer(() -> stopping)).frame(bytes);
      } catch (Shifter.Stopped e) {
        throw new NodeError("The node was stopped while sending the frame: it was not sent whole.");
      } catch (RuntimeException e) {
        String words = Errno.words(e, "set", what(c, chipPath(host)));
        letGo();
        host.alarm("Lines are not set: " + words);
        throw new NodeError(
            words + " The frame may have been sent in part; check before sending it again.", e);
      }
    } finally {
      frame.unlock();
    }
    host.log()
        .debug(
            "Sent "
                + Bytes.shortHex(bytes)
                + " in "
                + String.format(Locale.ROOT, "%.3f", done.nanos() / 1e6)
                + " ms ("
                + done.hertz()
                + " Hz).");
    if (c.resultPath() == null || c.resultPath().isBlank()) return Outputs.to("out", in);
    ObjectNode result = host.json().objectNode();
    result.put("sent", done.bytes());
    result.put("bits", 8 * done.bytes());
    result.put("milliseconds", Math.round(done.nanos() / 1e3) / 1e3);
    result.put("hertz", done.hertz());
    try {
      return Outputs.to("out", Path.parse(c.resultPath()).write(in, result));
    } catch (IllegalArgumentException e) {
      throw new NodeError(
          "The frame was sent, but what was done could not be written at "
              + c.resultPath()
              + ": "
              + e.getMessage(),
          e);
    }
  }

  @Override
  public void stop(NodeHost<Config> host) {
    stopping = true; // a frame going on ends within 20 ms, its lines at rest
    frame.lock();
    try {
      LineSet set = lines;
      if (set != null) {
        try {
          Shifter.Settings s = settings(host.config());
          set.set(s.idle(), s.mask()); // they keep these levels after the node has let go
        } catch (RuntimeException | NodeError ignored) {
          // a chip that has gone: nothing more can be set
        }
      }
      letGo();
    } finally {
      frame.unlock();
    }
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    Help.checkLine("dataLine", c.dataLine(), problems);
    Help.checkLine("clockLine", c.clockLine(), problems);
    if (c.latchLine() != null) Help.checkLine("latchLine", c.latchLine(), problems);
    if (c.dataLine() != null && c.dataLine().equals(c.clockLine())) {
      problems.add(Problem.error("clockLine", "The clock line cannot be the data line."));
    }
    if (c.latchLine() != null
        && (c.latchLine().equals(c.dataLine()) || c.latchLine().equals(c.clockLine()))) {
      problems.add(
          Problem.error("latchLine", "The latch line cannot be the data line or the clock line."));
    }
    if (c.bitRate() != null && (c.bitRate() < 1 || c.bitRate() > MAX_HERTZ)) {
      problems.add(Problem.error("bitRate", "The bit rate is 1 Hz to " + MAX_HERTZ + " Hz."));
    }
    String source = c.source() == null ? Bytes.FROM_MESSAGE : c.source();
    switch (source) {
      case Bytes.FIXED -> {
        try {
          byte[] b = Bytes.hex(c.bytes() == null ? "" : c.bytes(), "the fixed bytes");
          if (b.length == 0) problems.add(Problem.error("bytes", "Give 1 byte or more to send."));
          if (b.length > MAX_BYTES) {
            problems.add(Problem.error("bytes", "At most " + MAX_BYTES + " bytes in one frame."));
          } else if (b.length > 0
              && c.bitRate() != null
              && c.bitRate() >= 1
              && c.bitRate() <= MAX_HERTZ) {
            double seconds = settings(c).seconds(b.length);
            if (seconds > Shifter.MAX_SECONDS) {
              problems.add(
                  Problem.error(
                      "bitRate",
                      b.length
                          + " bytes at "
                          + c.bitRate()
                          + " Hz would take "
                          + duration(seconds)
                          + "; at most "
                          + (int) Shifter.MAX_SECONDS
                          + " seconds per Modcron message."));
            }
          }
        } catch (NodeError e) {
          problems.add(Problem.error("bytes", e.getMessage()));
        }
      }
      case Bytes.FROM_ATTACHMENT -> {
        if (c.attachment() == null || c.attachment().isBlank()) {
          problems.add(Problem.error("attachment", "Name the attachment whose bytes are sent."));
        }
      }
      default -> {
        String p = c.dataPath() == null || c.dataPath().isBlank() ? "payload" : c.dataPath();
        if (!Path.isValid(p)) problems.add(Problem.error("dataPath", "Not a path: " + p));
      }
    }
    if (c.resultPath() != null && !c.resultPath().isBlank() && !Path.isValid(c.resultPath())) {
      problems.add(Problem.error("resultPath", "Not a path: " + c.resultPath()));
    }
    return problems;
  }

  /** The settings of a frame; a bit rate out of range is refused in words. */
  static Shifter.Settings settings(Config c) throws NodeError {
    int hertz = c.bitRate() == null ? DEFAULT_HERTZ : c.bitRate();
    if (hertz < 1 || hertz > MAX_HERTZ) {
      throw new NodeError("The bit rate is " + hertz + " Hz: it must be 1 Hz to " + MAX_HERTZ + " Hz.");
    }
    return new Shifter.Settings(
        !LEAST_FIRST.equals(c.bitOrder()),
        IDLE_HIGH.equals(c.clockIdle()),
        c.latchLine() != null,
        !PULSE_LOW.equals(c.latchPulse()),
        hertz);
  }

  private void open(NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    if (c.dataLine() == null || c.clockLine() == null) {
      throw new Mistake("Choose the data line and the clock line, by their BCM numbers.");
    }
    if (c.dataLine().equals(c.clockLine())) {
      throw new Mistake("The clock line cannot be the data line (both are line " + c.dataLine() + ").");
    }
    if (c.latchLine() != null
        && (c.latchLine().equals(c.dataLine()) || c.latchLine().equals(c.clockLine()))) {
      throw new Mistake(
          "The latch line cannot be the data line or the clock line (line "
              + c.latchLine()
              + ").");
    }
    Shifter.Settings s = settings(c);
    GpioChip chip = Help.chip(host, c.chip());
    List<Integer> wanted = new ArrayList<>(List.of(c.dataLine(), c.clockLine()));
    if (c.latchLine() != null) wanted.add(c.latchLine());
    List<Claim> held = new ArrayList<>();
    try {
      for (int line : wanted) {
        held.add(
            Devices.claim(
                chip.asDevice(), Integer.toString(line), Header.describe(line), host.node()));
      }
      int[] numbers = wanted.stream().mapToInt(Integer::intValue).toArray();
      LineSet made = held.get(0).holdOther(LineSets.outputs(chip.path(), numbers, s.idle()));
      claims = new Claims(held);
      lines = made;
    } catch (NodeError | RuntimeException e) {
      new Claims(held).close();
      if (e instanceof NodeError n) throw n;
      throw new NodeError(Errno.words(e, "open", what(c, chip.path())), e);
    }
  }

  private void letGo() {
    Claims c = claims;
    claims = null;
    lines = null;
    if (c != null) c.close();
  }

  /** The alarm for lines that could not be taken: which lines, and why (who holds one, if known). */
  private static String notTaken(NodeHost<Config> host, String why) {
    return "Not taking " + what(host.config(), chipPath(host)) + ": " + why;
  }

  private static String chipPath(NodeHost<Config> host) {
    try {
      return Help.chip(host, host.config().chip()).path();
    } catch (NodeError e) {
      return GpioChip.DEFAULT_DEVICE;
    }
  }

  /** "data line 23 (header pin 16) and clock line 24 (header pin 18) of /dev/gpiochip0". */
  private static String what(Config c, String device) {
    String text =
        "data " + Header.describe(c.dataLine()) + " and clock " + Header.describe(c.clockLine());
    if (c.latchLine() != null) text += " and latch " + Header.describe(c.latchLine());
    return text + " of " + device;
  }

  private static String where(Config c) {
    String source = c.source() == null ? Bytes.FROM_MESSAGE : c.source();
    return switch (source) {
      case Bytes.FIXED -> c.bytes();
      case Bytes.FROM_ATTACHMENT -> c.attachment();
      default -> c.dataPath();
    };
  }

  /** "9.5 seconds", "5.5 minutes", "2.3 hours". */
  static String duration(double seconds) {
    if (seconds < 90) return String.format(Locale.ROOT, "%.1f seconds", seconds);
    if (seconds < 5400) return String.format(Locale.ROOT, "%.1f minutes", seconds / 60);
    return String.format(Locale.ROOT, "%.1f hours", seconds / 3600);
  }

  /** Settings that are a mistake, which waiting does not mend: the node refuses to start. */
  private static final class Mistake extends NodeError {
    Mistake(String words) {
      super(words);
    }
  }
}
