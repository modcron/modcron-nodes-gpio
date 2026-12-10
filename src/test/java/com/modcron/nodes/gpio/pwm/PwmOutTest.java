// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.pwm;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Configs;
import com.modcron.node.Problem;
import com.modcron.nodes.gpio.GpioChip;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.MockBackend;
import com.modcron.testing.NodeHarness;
import com.modcron.engine.LogQuery;
import com.modcron.kit.testing.SmallServer;
import com.pi4j.io.gpio.digital.DigitalState;
import com.pi4j.plugin.mock.provider.gpio.digital.MockDigitalOutput;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** PWM Out against Pi4J's mock provider, in a real engine. */
class PwmOutTest {

  static final String CHIP = "/dev/gpiochip0";

  @BeforeEach
  void fresh() {
    MockBackend.reset();
  }

  @AfterEach
  void nothingLeftOpen() {
    assertThat(Devices.openDevices()).as("devices left open").isZero();
  }

  static NodeHarness.Builder pwm(Map<String, ?> extra) {
    Map<String, Object> config = new HashMap<>(Map.of("chip", "pi", "line", 18));
    config.putAll(extra);
    return NodeHarness.of(PwmOut.class).service("pi", new GpioChip(CHIP)).config(config);
  }

  static MockDigitalOutput line() {
    for (int i = 0; i < 100 && !MockBackend.hasIo(18); i++) sleep(20);
    return MockBackend.output(18);
  }

  /** Every level change of the line from now on, with its time in nanoseconds. */
  record Change(long at, DigitalState to) {}

  static List<Change> watch(MockDigitalOutput out) {
    List<Change> changes = new CopyOnWriteArrayList<>();
    out.addListener(e -> changes.add(new Change(System.nanoTime(), e.state())));
    return changes;
  }

  /** The share of the time between the first and last rising edge that the line was high. */
  static double highShare(List<Change> changes) {
    int first = -1;
    int last = -1;
    for (int i = 0; i < changes.size(); i++) {
      if (changes.get(i).to() == DigitalState.HIGH) {
        if (first < 0) first = i;
        last = i;
      }
    }
    long high = 0;
    for (int i = first; i < last; i++) {
      if (changes.get(i).to() == DigitalState.HIGH) high += changes.get(i + 1).at() - changes.get(i).at();
    }
    return (double) high / (changes.get(last).at() - changes.get(first).at());
  }

  static long rising(List<Change> changes) {
    return changes.stream().filter(c -> c.to() == DigitalState.HIGH).count();
  }

  @Test
  void aFixedDutyRunsFromTheStartAtTheFrequencyAndTheLineIsLowAtStop() {
    MockDigitalOutput out;
    List<Change> changes;
    try (NodeHarness h = pwm(Map.of("duty", "fixed", "fixedDuty", 30, "frequency", 20)).start()) {
      out = line();
      changes = watch(out);
      sleep(1000);
      long n = rising(changes);
      assertThat(n).as("rising edges in 1 s at 20 Hz").isBetween(15L, 22L);
      assertThat(highShare(changes)).as("duty").isBetween(0.25, 0.35);
      assertThat(h.log()).anySatisfy(l -> assertThat(l).contains("for PWM at 20 Hz, 30 % duty."));
    }
    assertThat(out.config().shutdownState()).isEqualTo(DigitalState.LOW);
  }

  @Test
  void theDutyFromEachModcronMessageAndZeroAndHundredHoldTheLine() {
    try (NodeHarness h = pwm(Map.of("frequency", 50)).start()) {
      MockDigitalOutput out = line();
      List<Change> changes = watch(out);
      sleep(100);
      assertThat(changes).as("low until the first Modcron message").isEmpty();
      h.send("100");
      assertThat(h.next("out").payload().asInt()).isEqualTo(100);
      sleep(100);
      assertThat(out.state()).isEqualTo(DigitalState.HIGH);
      assertThat(rising(changes)).isEqualTo(1);
      h.send("0");
      h.next("out");
      sleep(100);
      assertThat(out.state()).isEqualTo(DigitalState.LOW);
      changes.clear();
      h.send("\"75 %\"");
      h.next("out");
      sleep(600);
      assertThat(rising(changes)).isBetween(20L, 32L);
      assertThat(highShare(changes)).isBetween(0.65, 0.85);
    }
  }

  @Test
  void aDutyThatIsNotOneGoesToTheErrorOutputInWords() {
    try (NodeHarness h = pwm(Map.of("dutyPath", "payload.duty")).start()) {
      h.send("{\"duty\": 101}");
      assertThat(h.nextError().error().what())
          .isEqualTo("Not a duty at payload.duty: 101. Expected a number of percent, 0 to 100.");
      h.send("{\"duty\": \"bright\"}");
      assertThat(h.nextError().error().what()).startsWith("Not a duty at payload.duty: \"bright\"");
      h.send("{}");
      assertThat(h.nextError().error().what())
          .isEqualTo("No duty at payload.duty: expected a number of percent, 0 to 100.");
    }
  }

  @Test
  void simulatedItLeavesTheLineAlone() {
    try (NodeHarness h = pwm(Map.of()).simulating(true).start()) {
      h.send("25");
      h.next("out");
      assertThat(MockBackend.hasIo(18)).isFalse();
      assertThat(h.log())
          .anySatisfy(
              l ->
                  assertThat(l)
                      .contains(
                          "Simulated: would run line 18 (header pin 12) at 100 Hz, 25 % duty; the"
                              + " line was left alone."));
    }
  }

  @Test
  void aChipThatGoesAwayStopsThePwmWithAnAlarmAndTheNextModcronMessageStartsItAgain() {
    try (NodeHarness h = pwm(Map.of("duty", "fixed", "fixedDuty", 50, "frequency", 100)).start()) {
      line();
      MockBackend.gone(CHIP, true);
      assertThat(h.awaitAlarm().text())
          .startsWith("Line 18 is not running PWM: Could not set line 18 (header pin 12) of"
              + " /dev/gpiochip0")
          .contains("no longer there");
      for (int i = 0; i < 100 && Devices.openDevices() > 0; i++) sleep(20);
      assertThat(Devices.openDevices()).isZero();
      MockBackend.gone(CHIP, false);
      h.send("{}");
      h.next("out");
      assertThat(h.alarm()).isNull();
      List<Change> changes = watch(line());
      sleep(200);
      assertThat(rising(changes)).isPositive();
    }
  }

  @Test
  void aChipServiceThatIsNoGpioChipRefusesTheStartWithWordsInTheLog() throws Exception {
    try (SmallServer server = SmallServer.start(PwmOut.class, GpioChip.class)) {
      server.service("pi", new GpioChip("/dev/ttyS0"));
      server.node("fan", "pwm-out", Map.of("chip", "pi", "line", 18));
      server.deploy();
      String said = null;
      for (int i = 0; i < 100 && said == null; i++) {
        for (var l : server.engine().operate().log(LogQuery.all(1000))) {
          if (l.text().contains("Not starting.")) said = l.text();
        }
        Thread.sleep(50);
      }
      assertThat(said)
          .isEqualTo(
              "'/dev/ttyS0' is not a GPIO chip's device: it is /dev/gpiochip followed by a number,"
                  + " such as /dev/gpiochip0. Not starting.");
      assertThat(MockBackend.opens).isZero();
    }
  }

  @Test
  void settingsAreCheckedInWords() {
    List<Problem> p =
        new PwmOut()
            .validate(
                Configs.build(
                    PwmOut.Config.class,
                    Map.of("chip", "pi", "line", 18, "frequency", 2000, "duty", "fixed",
                        "fixedDuty", 120)),
                null);
    assertThat(p)
        .extracting(Problem::message)
        .containsExactly(
            "A frequency from 0.1 Hz to 1000 Hz: software PWM is not exact enough above 1000 Hz.",
            "A duty is 0 to 100 %.");
  }

  static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      throw new AssertionError(e);
    }
  }
}
