// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.EngineEvent;
import com.modcron.engine.LogQuery;
import com.modcron.kit.testing.SmallServer;
import com.modcron.node.Message;
import com.modcron.node.NodeStatus;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.MockBackend;
import com.modcron.nodes.gpio.device.MockBackend.FakeLines;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Shift Out against the fake chip, in a real engine. */
class ShiftOutTest {

  static final String CHIP = "/dev/gpiochip0";

  @BeforeEach
  void fresh() {
    assertThat(Devices.openDevices()).as("devices left open by an earlier test").isZero();
    MockBackend.reset();
  }

  @AfterEach
  void nothingLeftOpen() {
    assertThat(Devices.openDevices()).as("devices left open").isZero();
  }

  /** A Blinkt!: data 23, clock 24. */
  static NodeHarness.Builder blinkt(Map<String, ?> extra) {
    Map<String, Object> config = new HashMap<>(Map.of("chip", "pi", "dataLine", 23, "clockLine", 24));
    config.putAll(extra);
    return NodeHarness.of(ShiftOut.class).service("pi", new GpioChip(CHIP)).config(config);
  }

  /** The one request for lines, once the node's start (on its own thread) has made it. */
  static FakeLines lines() {
    for (int i = 0; i < 200 && MockBackend.LINE_SETS.isEmpty(); i++) pause(20);
    assertThat(MockBackend.LINE_SETS).as("requests for lines").isNotEmpty();
    return MockBackend.LINE_SETS.getLast();
  }

  static void pause(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      throw new AssertionError(e);
    }
  }

  static String json(byte[] bytes) {
    return "[" + java.util.stream.IntStream.range(0, bytes.length).mapToObj(i -> "" + (bytes[i] & 0xff)).collect(Collectors.joining(",")) + "]";
  }

  @Test
  void aBlinktFrameIsOneModcronMessageOneLineRequestAndTheExpectedBitStream() {
    byte[] frame = FrameBits.blinkt();
    try (NodeHarness h = blinkt(Map.of()).start()) {
      h.send(json(frame));
      Message out = h.next("out");
      FakeLines fake = lines();
      assertThat(MockBackend.LINE_SETS).as("one request for both lines").hasSize(1);
      assertThat(fake.lines).containsExactly(23, 24);
      assertThat(fake.initial).as("clock at idle, data low").isZero();
      assertThat(FrameBits.read(fake, false)).isEqualTo(FrameBits.bits(frame, true));
      assertThat(fake.calls).hasSize(2 * 320 + 1);
      assertThat(fake.level()).as("at rest afterwards").isZero();
      // what was done, as the output says it
      assertThat(out.payload().get("sent").asInt()).isEqualTo(40);
      assertThat(out.payload().get("bits").asInt()).isEqualTo(320);
      assertThat(out.payload().get("milliseconds").asDouble())
          .as("320 bits at the default 20 kHz take 16 ms at the least")
          .isGreaterThanOrEqualTo(16.0);
      assertThat(out.payload().get("hertz").asLong()).isBetween(1L, 20_000L);
    }
    assertThat(MockBackend.LINE_SETS.getLast().closed).as("lines let go at stop").isTrue();
  }

  @Test
  void theLinesKeepTheirIdleLevelsAfterTheNodeStopsAndNothingElseWasTouched() {
    FakeLines fake;
    try (NodeHarness h = blinkt(Map.of("clockIdle", "high", "latchLine", 25, "latchPulse", "low")).start()) {
      fake = lines();
      assertThat(fake.lines).containsExactly(23, 24, 25);
      assertThat(fake.initial).as("clock high, data low, latch high").isEqualTo(2 | 4);
      h.send("[1]");
      h.next("out");
      assertThat(fake.level()).isEqualTo(2 | 4);
    }
    assertThat(fake.closed).isTrue();
    assertThat(fake.level()).as("the last call set them at rest").isEqualTo(2 | 4);
    assertThat(fake.calls.getLast()[1]).isEqualTo(7);
  }

  @Test
  void bytesComeTheWayOtherBusNodesTakeThem() {
    try (NodeHarness h = blinkt(Map.of("dataPath", "payload.leds", "resultPath", "payload.done")).start()) {
      h.send("{\"leds\": \"0x81 7e\"}");
      Message out = h.next("out");
      assertThat(out.payload().get("leds").asString()).isEqualTo("0x81 7e");
      assertThat(out.payload().get("done").get("sent").asInt()).isEqualTo(2);
      assertThat(FrameBits.read(lines(), false)).isEqualTo("1000000101111110");
    }
    MockBackend.reset();
    try (NodeHarness h = blinkt(Map.of("source", "an attachment", "resultPath", "", "bitOrder", "least significant bit first")).start()) {
      Message m = h.message("\"unchanged\"").withAttachment("frame", "application/octet-stream", new byte[] {(byte) 0x81, 0x03});
      h.send(m);
      assertThat(h.next("out").payload().asString()).as("empty result path: unchanged").isEqualTo("unchanged");
      assertThat(FrameBits.read(lines(), false)).isEqualTo("1000000111000000");
    }
    MockBackend.reset();
    try (NodeHarness h = blinkt(Map.of("source", "fixed (hex)", "bytes", "00 00 ff", "resultPath", "payload.shift")).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().get("shift").get("sent").asInt()).isEqualTo(3);
      assertThat(FrameBits.read(lines(), false)).isEqualTo("000000000000000011111111");
    }
  }

  @Test
  void aValueThatIsNotBytesOrTooMuchIsRefusedInWordsBeforeAnythingIsClocked() {
    try (NodeHarness h = blinkt(Map.of()).start()) {
      h.send("[1, 300]");
      assertThat(h.nextError().error().what())
          .isEqualTo("Item 1 at payload is 300, not a byte: each item is a whole number from 0 to 255.");
      h.send("\"not hex\"");
      assertThat(h.nextError().error().what()).contains("Not hex bytes in the text at payload");
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("Not bytes at payload");
      h.send("[]");
      assertThat(h.nextError().error().what())
          .isEqualTo("Nothing to send: a frame takes 1 byte or more.");
      h.send("\"" + "00".repeat(ShiftOut.MAX_BYTES + 1) + "\"");
      assertThat(h.nextError().error().what())
          .isEqualTo("4097 bytes is more than one frame takes: at most 4096 bytes at a time.");
      assertThat(lines().calls).as("nothing was clocked").isEmpty();
    }
  }

  @Test
  void aFrameThatWouldTakeLongerThanTenSecondsIsRefusedInWordsBeforeAnythingIsClocked() {
    try (NodeHarness h = blinkt(Map.of("bitRate", 100)).start()) {
      h.send("\"" + "a5".repeat(ShiftOut.MAX_BYTES) + "\"");
      assertThat(h.nextError().error().what())
          .startsWith("4096 bytes at 100 Hz would take 5.5 minutes; at most 10 seconds per Modcron message.");
      assertThat(lines().calls).isEmpty();
    }
  }

  @Test
  void aLineAnotherProgramHoldsRaisesTheAlarmAndEachModcronMessageTriesAgain() {
    String words = LineRequests.inUse("line 24 (header pin 18)", CHIP, "gpiomon");
    MockBackend.BUSY.put(24, words);
    try (NodeHarness h = blinkt(Map.of()).start()) {
      assertThat(h.awaitAlarm().text()).isEqualTo("Not taking data line 23 (header pin 16) and clock line 24 (header pin 18) of "
              + CHIP + ": " + words);
      assertThat(words).contains("is in use by 'gpiomon'").contains("Only one may use a line.");
      h.send("[1]");
      assertThat(h.nextError().error().what()).isEqualTo(words);
      MockBackend.BUSY.clear();
      h.send("[1]");
      h.next("out");
      assertThat(h.alarm()).isNull();
      assertThat(h.log()).anySatisfy(l -> assertThat(l).contains("Holding data line 23 (header pin 16) and clock line 24"));
      assertThat(FrameBits.read(lines(), false)).isEqualTo("00000001");
    }
  }

  @Test
  void aChipThatIsNotThereAndOneThatGoesAwayMidWayAreSaidInWords() {
    MockBackend.gone(CHIP, true);
    try (NodeHarness h = blinkt(Map.of()).start()) {
      assertThat(h.awaitAlarm().text()).startsWith("Not taking data line 23 (header pin 16) and clock line 24 (header pin 18) of "
              + CHIP + ": There is no GPIO chip " + CHIP);
      h.send("[1]");
      assertThat(h.nextError().error().what()).contains("There is no GPIO chip " + CHIP);
      MockBackend.gone(CHIP, false);
      h.send("[1]");
      h.next("out");
      FakeLines first = lines();
      // now the chip goes while the lines are held
      MockBackend.gone(CHIP, true);
      h.send("[1, 2]");
      assertThat(h.nextError().error().what())
          .startsWith("Could not set data line 23 (header pin 16) and clock line 24 (header pin 18) of /dev/gpiochip0")
          .contains("no longer there")
          .contains("The frame may have been sent in part; check before sending it again.");
      assertThat(Devices.openDevices()).as("let go").isZero();
      MockBackend.gone(CHIP, false);
      h.send("[3]");
      h.next("out");
      assertThat(MockBackend.LINE_SETS).hasSize(2);
      assertThat(FrameBits.read(lines(), false)).isEqualTo("00000011");
      assertThat(h.alarm()).isNull();
      assertThat(first).isNotSameAs(lines());
    }
  }

  @Test
  void aStopDuringAFrameEndsItQuicklyWithTheLinesAtRest() {
    NodeHarness h = blinkt(Map.of("bitRate", 2)).start(); // 1 byte at 2 Hz: 8 s
    FakeLines fake = lines();
    h.send("[255]");
    for (int i = 0; i < 100 && fake.calls.size() < 3; i++) pause(20);
    assertThat(fake.calls.size()).as("the frame is going").isGreaterThanOrEqualTo(3);
    long t = System.nanoTime();
    h.close();
    assertThat(Duration.ofNanos(System.nanoTime() - t)).as("time to stop").isLessThan(Duration.ofSeconds(6)); // the frame would take 8 s
    assertThat(fake.closed).isTrue();
    assertThat(fake.level()).isZero();
  }

  @Test
  void framesGoOneAtATimeInTheOrderTheyCame() {
    try (NodeHarness h = blinkt(Map.of("bitRate", 1_000_000)).start()) {
      for (int i = 1; i <= 5; i++) h.send("[" + i + "]");
      for (int i = 1; i <= 5; i++) h.next("out");
      FakeLines fake = lines();
      assertThat(fake.calls).hasSize(5 * 17);
      String expected = "";
      for (int i = 1; i <= 5; i++) expected += FrameBits.bits(new byte[] {(byte) i}, true);
      assertThat(FrameBits.read(fake, false)).isEqualTo(expected);
    }
  }

  @Test
  void theRateReachedIsNeverAboveTheRateSet() {
    try (NodeHarness h = blinkt(Map.of("bitRate", 20_000)).start()) {
      h.send("[1, 2, 3, 4]");
      Message out = h.next("out");
      assertThat(out.payload().get("hertz").asLong()).isLessThanOrEqualTo(20_000);
      assertThat(out.payload().get("milliseconds").asDouble()).isGreaterThanOrEqualTo(32 * 0.05);
    }
  }

  @Test
  void simulatedItClocksNothingAndSaysWhatItWouldSend() {
    try (NodeHarness h = blinkt(Map.of()).simulating(true).start()) {
      h.send("[1, 2]");
      assertThat(h.next("out").payload().toString()).isEqualTo("[1,2]");
      assertThat(h.log())
          .anySatisfy(
              l ->
                  assertThat(l)
                      .contains(
                          "Simulated: would send 01 02 on data line 23 (header pin 16) and clock line"
                              + " 24 (header pin 18) of /dev/gpiochip0 at up to 20000 Hz; the lines"
                              + " were left alone."));
    }
    assertThat(MockBackend.opens).isZero();
    assertThat(MockBackend.LINE_SETS).isEmpty();
  }

  static List<String> said(SmallServer server, List<EngineEvent> events) {
    return TwoNodesOneLineTest.said(server, events);
  }

  @Test
  void aNodeOfAnotherKindOnALineIsNamedAndTheRefusedNodeHoldsNothing() throws Exception {
    List<EngineEvent> events = new CopyOnWriteArrayList<>();
    try (SmallServer server = SmallServer.start(GpioOut.class, ShiftOut.class, GpioChip.class)) {
      server.engine().monitor().onEvent(events::add);
      server.service("pi", new GpioChip(CHIP));
      server.node("lamp", "gpio-out", Map.of("chip", "pi", "line", 24));
      server.node("strip", "shift-out", Map.of("chip", "pi", "dataLine", 23, "clockLine", 24));
      server.node("other", "shift-out", Map.of("chip", "pi", "dataLine", 5, "clockLine", 6));
      server.deploy();
      String refusal = TwoNodesOneLineTest.awaitRefusal(server, events);
      assertThat(refusal)
          .containsAnyOf(
              "Line 24 (header pin 18) of /dev/gpiochip0 is already used by node 'lamp' in flow",
              "Line 24 (header pin 18) of /dev/gpiochip0 is already used by node 'strip' in flow");
      for (int i = 0; i < 100; i++) {
        var strip = server.engine().monitor().status(null, null).stream().filter(r -> r.nodeId().equals("strip")).findFirst();
        var lamp = server.engine().monitor().status(null, null).stream().filter(r -> r.nodeId().equals("lamp")).findFirst();
        if ((strip.isPresent() && strip.get().status() == NodeStatus.HARD_FAILED)
            || (lamp.isPresent() && lamp.get().status() == NodeStatus.HARD_FAILED)) break;
        pause(50);
      }
    }
    assertThat(Devices.openDevices()).isZero();
  }

  @Test
  void theSameLineTwiceIsAMistakeSaidInWordsAndNothingIsDeployedOrOpened() throws Exception {
    try (SmallServer server = SmallServer.start(ShiftOut.class, GpioChip.class)) {
      server.service("pi", new GpioChip(CHIP));
      server.node("strip", "shift-out", Map.of("chip", "pi", "dataLine", 23, "clockLine", 23));
      assertThat(org.assertj.core.api.Assertions.catchThrowable(server::deploy))
          .isInstanceOf(com.modcron.engine.DraftInvalid.class);
    }
    assertThat(MockBackend.LINE_SETS).isEmpty();
  }

  private static ShiftOut.Config config(Integer data, Integer clock, Integer latch, Integer rate, String source, String bytes) {
    return new ShiftOut.Config("pi", data, clock, latch, null, null, null, rate, source, null, null, bytes, null);
  }

  @Test
  void theDefaultBitRateIsOneAStripReadsEveryFrameAtAndTheHelpSaysWhatToDoWhenItDoesNot() throws Exception {
    // a real APA102 strip (8 pixels, Raspberry Pi 5) read every frame at 20 and 40 kHz, and lost some from 60 kHz up; the default is the lower of the two
    com.modcron.node.Field bitRate = null;
    for (var component : ShiftOut.Config.class.getRecordComponents()) {
      if (component.getName().equals("bitRate")) {
        bitRate = component.getAnnotation(com.modcron.node.Field.class);
      }
    }
    assertThat(bitRate).isNotNull();
    assertThat(bitRate.defaultValue()).isEqualTo("20000");
    assertThat(ShiftOut.DEFAULT_HERTZ).isEqualTo(20_000);
    assertThat(bitRate.help()).contains("lower the bit rate");
  }

  @Test
  void theSettingsFormSaysWhatIsWrongBeforeTheNodeRuns() {
    ShiftOut node = new ShiftOut();
    assertThat(node.validate(config(23, 24, null, 100_000, null, null), null)).isEmpty();
    assertThat(node.validate(config(23, 23, null, null, null, null), null))
        .extracting(p -> p.field() + ": " + p.message())
        .contains("clockLine: The clock line cannot be the data line.");
    assertThat(node.validate(config(23, 24, 24, null, null, null), null))
        .extracting(p -> p.field())
        .contains("latchLine");
    assertThat(node.validate(config(null, 24, null, null, null, null), null))
        .extracting(p -> p.field())
        .contains("dataLine");
    assertThat(node.validate(config(23, 24, null, 0, null, null), null))
        .extracting(p -> p.message())
        .contains("The bit rate is 1 Hz to 1000000 Hz.");
    assertThat(node.validate(config(23, 24, null, 1_000_001, null, null), null)).isNotEmpty();
    assertThat(node.validate(config(23, 24, null, 100, "fixed (hex)", "aa ".repeat(4096)), null))
        .extracting(p -> p.message())
        .anyMatch(m -> m.startsWith("4096 bytes at 100 Hz would take 5.5 minutes; at most 10 seconds"));
    assertThat(node.validate(config(23, 24, null, null, "fixed (hex)", "zz"), null))
        .extracting(p -> p.field())
        .contains("bytes");
  }
}
