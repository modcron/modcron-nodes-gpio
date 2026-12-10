// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.MockBackend;
import com.modcron.testing.NodeHarness;
import com.pi4j.io.gpio.digital.DigitalState;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** GPIO Out against Pi4J's mock provider, in a real engine. */
class GpioOutTest {

  static final String CHIP = "/dev/gpiochip0";

  @BeforeEach
  void fresh() {
    // a claim left by an earlier test (another node id) would refuse this test's start
    assertThat(Devices.openDevices()).as("devices left open by an earlier test").isZero();
    MockBackend.reset();
  }

  @AfterEach
  void nothingLeftOpen() {
    assertThat(Devices.openDevices()).as("devices left open").isZero();
  }

  static NodeHarness.Builder out(Map<String, ?> extra) {
    Map<String, Object> config = new HashMap<>(Map.of("chip", "pi", "line", 18));
    config.putAll(extra);
    return NodeHarness.of(GpioOut.class).service("pi", new GpioChip(CHIP)).config(config);
  }

  static DigitalState level() {
    return line().state();
  }

  /** The output on line 18, once the node's start (on its own thread) has made it. */
  static com.pi4j.plugin.mock.provider.gpio.digital.MockDigitalOutput line() {
    for (int i = 0; i < 100 && !MockBackend.hasIo(18); i++) {
      try {
        Thread.sleep(20);
      } catch (InterruptedException e) {
        throw new AssertionError(e);
      }
    }
    return MockBackend.output(18);
  }

  @Test
  void setsTheLevelFromTheModcronMessageInEveryUsualSpelling() {
    try (NodeHarness h = out(Map.of()).start()) {
      assertThat(level()).as("initial level").isEqualTo(DigitalState.LOW);
      String[][] cases = {
        {"true", "HIGH"}, {"false", "LOW"}, {"1", "HIGH"}, {"0", "LOW"},
        {"\"high\"", "HIGH"}, {"\"LOW\"", "LOW"}, {"\"on\"", "HIGH"}, {"\" Off \"", "LOW"}
      };
      for (String[] c : cases) {
        h.send(c[0]);
        Message passed = h.next("out");
        assertThat(passed.payload().toString()).isEqualTo(h.message(c[0]).payload().toString());
        assertThat(level()).as(c[0]).isEqualTo(DigitalState.valueOf(c[1]));
      }
    }
  }

  @Test
  void aValueThatIsNotALevelGoesToTheErrorOutputInWords() {
    try (NodeHarness h = out(Map.of("levelPath", "payload.on")).start()) {
      h.send("{\"on\": \"maybe\"}");
      assertThat(h.nextError().error().what()).contains("Not a level at payload.on: \"maybe\"");
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("No level at payload.on");
      h.send("{\"on\": 2}");
      assertThat(h.nextError().error().what()).contains("Not a level");
      assertThat(level()).isEqualTo(DigitalState.LOW);
    }
  }

  @Test
  void fixedAndToggle() {
    try (NodeHarness h = out(Map.of("level", "high")).start()) {
      h.send("{}");
      h.next("out");
      assertThat(level()).isEqualTo(DigitalState.HIGH);
    }
    try (NodeHarness h = out(Map.of("level", "toggle", "resultPath", "payload.gpio")).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().get("gpio").toString())
          .isEqualTo("{\"line\":18,\"level\":1}");
      h.send("{}");
      assertThat(h.next("out").payload().get("gpio").get("level").asInt()).isZero();
    }
  }

  @Test
  void initialLevelAtStartAndLevelAtStop() {
    MockBackend.reset();
    try (NodeHarness h = out(Map.of("initial", "high", "atStop", "low")).start()) {
      var line = line();
      assertThat(line.state()).isEqualTo(DigitalState.HIGH);
      assertThat(line.config().initialState()).isEqualTo(DigitalState.HIGH);
      assertThat(line.config().shutdownState()).isEqualTo(DigitalState.LOW);
    }
    try (NodeHarness h = out(Map.of("atStop", "leave as it is")).start()) {
      var line = line();
      assertThat(line.config().shutdownState()).isNull();
    }
  }

  @Test
  void simulatedItLeavesTheLineAlone() {
    try (NodeHarness h = out(Map.of("level", "high")).simulating(true).start()) {
      h.send("{}");
      h.next("out");
      assertThat(MockBackend.hasIo(18)).isFalse();
      assertThat(h.log())
          .anySatisfy(
              l -> assertThat(l).contains("Simulated: would set high line 18 (header pin 12)"));
    }
  }

  @Test
  void aChipThatWentAwaySendsToTheErrorOutputAndTheNextModcronMessageOpensTheLineAgain() {
    try (NodeHarness h = out(Map.of()).start()) {
      line();
      MockBackend.gone(CHIP, true);
      h.send("true");
      assertThat(h.nextError().error().what())
          .contains("Could not set line 18 (header pin 12) of /dev/gpiochip0")
          .contains("no longer there");
      assertThat(Devices.openDevices()).isZero();
      h.send("true");
      assertThat(h.nextError().error().what()).contains("There is no GPIO chip /dev/gpiochip0");
      assertThat(h.alarm().text()).contains("Line 18 is not set: There is no GPIO chip");
      MockBackend.gone(CHIP, false);
      h.send("true");
      h.next("out");
      assertThat(level()).isEqualTo(DigitalState.HIGH);
      assertThat(h.alarm()).isNull();
    }
  }
}
