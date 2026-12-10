// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import com.modcron.kit.testing.SmallServer;
import com.modcron.nodes.gpio.device.Backend;
import com.modcron.nodes.gpio.device.MockBackend;
import com.pi4j.io.gpio.digital.DigitalState;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The smallest server Modcron is made for (a 128 MB heap), two GPIO In nodes at once, each flooded
 * with 200,000 edges as fast as a thread can make them: edges are sent or left out, the heap holds
 * and the server never exits.
 */
class LimitTest {

  @Test
  void twoFloodedInputsAtTheSmallestHeap() throws Exception {
    SmallHeap.Result r = SmallHeap.run(TwoFloods.class);
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
    assertThat(r.output()).contains("arrived ");
    System.out.println(
        "LimitTest: "
            + r.output().lines().filter(l -> l.startsWith("arrived")).findFirst().orElse(""));
  }

  /** Run in a JVM of its own at -Xmx128m by {@link SmallHeap}. */
  public static final class TwoFloods {
    public static void main(String[] args) throws Exception {
      System.setProperty(Backend.TEST_BACKEND, MockBackend.class.getName());
      int edges = 200_000;
      try (SmallServer server = SmallServer.start(GpioIn.class, GpioChip.class)) {
        server.service("pi", new GpioChip("/dev/gpiochip0"));
        server.node("a", "gpio-in", Map.of("chip", "pi", "line", 17)).toSink("a", "out");
        server.node("b", "gpio-in", Map.of("chip", "pi", "line", 27)).toSink("b", "out");
        server.deploy();
        server.engine().monitor().awaitTriggersListening();
        Thread fa = Thread.ofPlatform().start(() -> flood(17, edges));
        Thread fb = Thread.ofPlatform().start(() -> flood(27, edges));
        fa.join();
        fb.join();
        // what was not left out arrives; wait until nothing more does
        int arrived = -1;
        for (int i = 0; i < 60 && arrived != server.arrived().size(); i++) {
          arrived = server.arrived().size();
          Thread.sleep(1000);
        }
        System.out.println("arrived " + arrived + " of " + 2 * edges);
        System.exit(arrived > 0 && arrived <= 2 * edges ? 0 : 1);
      }
    }

    static void flood(int line, int edges) {
      var input = MockBackend.input(line);
      for (int i = 0; i < edges; i++)
        input.mockState(i % 2 == 0 ? DigitalState.HIGH : DigitalState.LOW);
    }
  }
}
