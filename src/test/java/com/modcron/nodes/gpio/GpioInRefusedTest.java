// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.MockBackend;
import com.modcron.testing.NodeHarness;
import com.pi4j.io.gpio.digital.DigitalState;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * GPIO In when the engine refuses its messages: the inbox after it is paused and the inboxes'
 * byte budget is full, so each emit is refused (Overloaded). An edge refused then is told (log and
 * alarm), never lost without a word; once there is room, edges arrive again.
 */
class GpioInRefusedTest {

  @BeforeEach
  void fresh() {
    assertThat(Devices.openDevices()).as("devices left open by an earlier test").isZero();
    MockBackend.reset();
  }

  @AfterEach
  void nothingLeftOpen() {
    assertThat(Devices.openDevices()).as("devices left open").isZero();
  }

  @Test
  void anEdgeRefusedByAFullInboxIsToldAndEdgesFlowAgainOnceThereIsRoom() throws Exception {
    try (NodeHarness h =
        NodeHarness.of(GpioIn.class)
            .service("pi", new GpioChip(GpioInTest.CHIP))
            .config(Map.of("chip", "pi", "line", 17))
            .inboxBytes(1 << 20)
            .start()) {
      h.engine().operate().perform("harness", "harness-output-out", "pause", null);
      var line = MockBackend.input(17);
      // fill the budget, slowly enough that the node's own queue never overflows
      long refusedBefore = h.report().refused();
      long end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
      int i = 0;
      while (h.report().refused() == refusedBefore && System.nanoTime() < end) {
        for (int k = 0; k < 200; k++, i++)
          line.mockState(i % 2 == 0 ? DigitalState.HIGH : DigitalState.LOW);
        Thread.sleep(20);
      }
      assertThat(h.report().refused()).as("the engine refused an edge").isGreaterThan(refusedBefore);
      h.advance(GpioIn.CHECK);
      Thread.sleep(300);
      h.advance(GpioIn.CHECK);
      assertThat(h.awaitAlarm().text()).contains("were left out");
      assertThat(h.log()).anyMatch(l -> l.contains("were left out"));
      // room again: the output takes what waits, and a new edge arrives
      h.engine().operate().perform("harness", "harness-output-out", "resume", null);
      while (h.poll("out", Duration.ofMillis(500)) != null) {}
      line.mockState(i % 2 == 0 ? DigitalState.HIGH : DigitalState.LOW);
      assertThat(h.poll("out", Duration.ofSeconds(5))).as("an edge after room").isNotNull();
    }
  }
}
