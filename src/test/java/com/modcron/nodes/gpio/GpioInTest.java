// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.node.Message;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.MockBackend;
import com.modcron.testing.NodeHarness;
import com.pi4j.io.gpio.digital.DigitalState;
import com.pi4j.io.gpio.digital.PullResistance;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** GPIO In against Pi4J's mock provider, in a real engine. */
class GpioInTest {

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

  static NodeHarness.Builder in(Map<String, ?> extra) {
    Map<String, Object> config = new HashMap<>(Map.of("chip", "pi", "line", 17));
    config.putAll(extra);
    return NodeHarness.of(GpioIn.class).service("pi", new GpioChip(CHIP)).config(config);
  }

  @Test
  void sendsBothEdgesWithLevelTimeAndChip() {
    try (NodeHarness h = in(Map.of()).start()) {
      MockBackend.input(17).mockState(DigitalState.HIGH);
      Message up = h.next("out");
      assertThat(up.payload().get("line").asInt()).isEqualTo(17);
      assertThat(up.payload().get("level").asInt()).isEqualTo(1);
      assertThat(up.payload().get("edge").asString()).isEqualTo("rising");
      assertThat(up.payload().get("chip").asString()).isEqualTo(CHIP);
      assertThat(up.payload().get("at").asString()).isNotBlank();
      MockBackend.input(17).mockState(DigitalState.LOW);
      Message down = h.next("out");
      assertThat(down.payload().get("level").asInt()).isZero();
      assertThat(down.payload().get("edge").asString()).isEqualTo("falling");
    }
  }

  @Test
  void sendsOnlyTheEdgesAsked() {
    try (NodeHarness h = in(Map.of("edges", "falling")).start()) {
      var line = MockBackend.input(17);
      line.mockState(DigitalState.HIGH);
      line.mockState(DigitalState.LOW);
      line.mockState(DigitalState.HIGH);
      line.mockState(DigitalState.LOW);
      assertThat(h.next("out").payload().get("edge").asString()).isEqualTo("falling");
      assertThat(h.next("out").payload().get("edge").asString()).isEqualTo("falling");
      h.expectNothing(Duration.ofMillis(200));
    }
  }

  @Test
  void sendsTheLevelAtStartWhenAsked() {
    try (NodeHarness h = in(Map.of("sendInitial", true)).start()) {
      Message first = h.next("out");
      assertThat(first.payload().get("edge").asString()).isEqualTo("initial");
      assertThat(first.payload().get("level").asInt()).isZero();
    }
    try (NodeHarness h = in(Map.of()).start()) {
      h.expectNothing(Duration.ofMillis(200));
    }
  }

  @Test
  void setsThePullResistorAndSendsNoDebounceToTheChip() {
    try (NodeHarness h = in(Map.of("pull", "up")).start()) {
      var line = MockBackend.input(17);
      assertThat(line.config().pull()).isEqualTo(PullResistance.PULL_UP);
      assertThat(line.config().debounce()).isZero();
      assertThat(line.config().bus()).isZero();
    }
  }

  @Test
  void debounceSendsOnlyALevelThatHeld() {
    try (NodeHarness h = in(Map.of("debounceMs", 100)).start()) {
      var line = MockBackend.input(17);
      // a button pressed: it bounces, then holds high
      for (int i = 0; i < 5; i++) {
        line.mockState(DigitalState.HIGH);
        line.mockState(DigitalState.LOW);
      }
      line.mockState(DigitalState.HIGH);
      Message press = h.next("out", Duration.ofSeconds(5));
      assertThat(press.payload().get("edge").asString()).isEqualTo("rising");
      h.expectNothing(Duration.ofMillis(300));
      // a blip shorter than the debounce time comes back to the level before: nothing is sent
      line.mockState(DigitalState.LOW);
      line.mockState(DigitalState.HIGH);
      h.expectNothing(Duration.ofMillis(400));
    }
  }

  @Test
  void validateRefusesALineOutOfRangeAndWarnsOffTheHeader() {
    assertThatThrownBy(() -> in(Map.of("line", 600)).start())
        .hasMessageContaining("A line is a BCM number from 0 to 511");
    assertThatThrownBy(() -> in(Map.of("debounceMs", 20_000)).start())
        .hasMessageContaining("0 to 10,000 milliseconds");
    var problems = new GpioIn().validate(new GpioIn.Config("pi", 40, null, null, null, null), null);
    assertThat(problems)
        .singleElement()
        .satisfies(p -> assertThat(p.message()).contains("not on a Raspberry Pi's 40-pin header"));
  }

  @Test
  void aChipServiceThatIsNotAGpioChipIsRefusedInWords() {
    assertThatThrownBy(() ->
            NodeHarness.of(GpioIn.class)
                .service("pi", new GpioChip("/dev/i2c-1"))
                .config(Map.of("chip", "pi", "line", 17))
                .start())
        .hasMessageContaining("'/dev/i2c-1' is not a GPIO chip's device");
  }

  @Test
  void aMissingChipRaisesTheAlarmInWordsAndTheNodeListensOnceItComes() {
    MockBackend.gone(CHIP, true);
    try (NodeHarness h = in(Map.of()).start()) {
      assertThat(h.awaitAlarm().text())
          .contains("not being listened to")
          .contains("There is no GPIO chip /dev/gpiochip0");
      MockBackend.gone(CHIP, false);
      for (int i = 0; i < 40 && h.alarm() != null; i++) h.advance(GpioIn.CHECK);
      assertThat(h.alarm()).isNull();
      MockBackend.input(17).mockState(DigitalState.HIGH);
      assertThat(h.next("out").payload().get("edge").asString()).isEqualTo("rising");
    }
  }

  @Test
  void aChipThatGoesAwayRaisesTheAlarmAndTheNodeOpensTheLineAgainWhenItIsBack() {
    try (NodeHarness h = in(Map.of()).start()) {
      MockBackend.input(17).mockState(DigitalState.HIGH);
      assertThat(h.next("out").payload().get("edge").asString()).isEqualTo("rising");

      MockBackend.gone(CHIP, true);
      h.advance(GpioIn.CHECK);
      var alarm = h.awaitAlarm();
      assertThat(alarm.text()).contains("was lost").contains("no longer there");
      assertThat(Devices.openDevices()).as("the lost line was let go").isZero();
      h.advance(GpioIn.CHECK.multipliedBy(3));
      assertThat(h.alarm().text())
          .contains("not being listened to")
          .contains("There is no GPIO chip");

      // back, and the line went low while it was away: sent as an edge
      MockBackend.gone(CHIP, false);
      for (int i = 0; i < 40 && h.alarm() != null; i++) h.advance(GpioIn.CHECK);
      assertThat(h.alarm()).isNull();
      assertThat(h.log()).anySatisfy(l -> assertThat(l).contains("again"));
      Message missed = h.next("out");
      assertThat(missed.payload().get("edge").asString()).isEqualTo("falling");
      MockBackend.input(17).mockState(DigitalState.HIGH);
      assertThat(h.next("out").payload().get("edge").asString()).isEqualTo("rising");
    }
  }

  @Test
  void aBurstFasterThanTheFlowIsLeftOutCountedAndNeverHolds() {
    try (NodeHarness h = in(Map.of()).start()) {
      var line = MockBackend.input(17);
      long began = System.nanoTime();
      for (int i = 0; i < 10_000; i++)
        line.mockState(i % 2 == 0 ? DigitalState.HIGH : DigitalState.LOW);
      long tookMs = (System.nanoTime() - began) / 1_000_000;
      assertThat(tookMs).as("reporting an edge never waits for the flow").isLessThan(5_000);
      h.advance(GpioIn.CHECK);
      int sent = 0;
      while (h.poll("out", Duration.ofMillis(500)) != null) sent++;
      assertThat(sent).isPositive().isLessThanOrEqualTo(10_000);
      if (sent < 10_000) {
        assertThat(h.awaitAlarm().text())
            .contains("were left out: they came faster than the flow took them");
      }
    }
  }

  @Test
  void stopLetsGoOfTheLineAndTheChip() {
    try (NodeHarness h = in(Map.of()).start()) {
      assertThat(Devices.openDevices()).isEqualTo(1);
    }
    assertThat(Devices.openDevices()).isZero();
    assertThat(MockBackend.hasIo(17)).isFalse();
  }
}
