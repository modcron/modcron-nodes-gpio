// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.EngineEvent;
import com.modcron.engine.LogQuery;
import com.modcron.kit.testing.SmallServer;
import com.modcron.node.NodeStatus;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.MockBackend;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Two nodes of one server naming the same line: the second refuses to start, in words. */
class TwoNodesOneLineTest {

  @BeforeEach
  void fresh() {
    MockBackend.reset();
  }

  /** Every event and node log line of the server so far. */
  static List<String> said(SmallServer server, List<EngineEvent> events) {
    List<String> all = new ArrayList<>();
    events.forEach(e -> all.add(e.nodeId() + ": " + e.text()));
    server
        .engine()
        .operate()
        .log(LogQuery.all(1000))
        .forEach(l -> all.add(l.nodeId() + ": " + l.text()));
    return all;
  }

  private static EngineEvent awaitEvent(List<EngineEvent> events, String kind)
      throws InterruptedException {
    for (int i = 0; i < 100; i++) {
      for (EngineEvent e : events) if (e.kind().equals(kind)) return e;
      Thread.sleep(50);
    }
    throw new AssertionError("No " + kind + " event; events: " + events);
  }

  static String awaitRefusal(SmallServer server, List<EngineEvent> events)
      throws InterruptedException {
    for (int i = 0; i < 100; i++) {
      for (String s : said(server, events)) if (s.contains("already used by node")) return s;
      Thread.sleep(50);
    }
    throw new AssertionError("No refusal; said: " + said(server, events));
  }

  @Test
  void aSecondTriggerOnALineRefusesToStartNamingTheFirst() throws Exception {
    List<EngineEvent> events = new CopyOnWriteArrayList<>();
    try (SmallServer server = SmallServer.start(GpioIn.class, GpioChip.class)) {
      server.engine().monitor().onEvent(events::add);
      server.service("pi", new GpioChip("/dev/gpiochip0"));
      server
          .node("doorbell", "gpio-in", Map.of("chip", "pi", "line", 17))
          .toSink("doorbell", "out");
      server.node("button", "gpio-in", Map.of("chip", "pi", "line", 17)).toSink("button", "out");
      server.node("other", "gpio-in", Map.of("chip", "pi", "line", 27)).toSink("other", "out");
      server.deploy();
      server.engine().monitor().awaitTriggersListening();
      // The alarm cuts a long cause at its end, so which text is read matters: the whole refusal
      // is in the crash's event and the node log, its start in the alarm.
      EngineEvent crash = awaitEvent(events, "node-crashed");
      String refused = crash.nodeId();
      assertThat(refused).isIn("doorbell", "button");
      String holder = refused.equals("doorbell") ? "button" : "doorbell";
      String start =
          "Line 17 (header pin 11) is already used by node '"
              + holder
              + "': pick another, or remove one node.";
      String whole =
          start
              + " Only one node may use it. Device /dev/gpiochip0, used in flow 'kit-small'.";
      assertThat(crash.text()).contains(whole);
      assertThat(server.engine().operate().log(LogQuery.all(1000)))
          .anyMatch(l -> refused.equals(l.nodeId()) && l.text().equals(whole + " Not starting."));
      // Some Modcron versions raise no alarm for a crashed trigger. Where one is raised, it is
      // there before the crash's event.
      assertThat(events)
          .filteredOn(e -> e.kind().equals("node-alarm") && refused.equals(e.nodeId()))
          .allSatisfy(e -> assertThat(e.text()).contains(start));
      boolean doorbell = server.engine().monitor().listening("doorbell");
      boolean button = server.engine().monitor().listening("button");
      assertThat(doorbell ^ button).as("exactly one of the two listens").isTrue();
      assertThat(server.engine().monitor().listening("other")).as("another line is fine").isTrue();
      assertThat(MockBackend.opens).as("one context for the chip").isEqualTo(1);
    }
    assertThat(Devices.openDevices()).isZero();
  }

  @Test
  void anOutputOnALineATriggerHoldsRefusesToStart() throws Exception {
    List<EngineEvent> events = new CopyOnWriteArrayList<>();
    try (SmallServer server = SmallServer.start(GpioIn.class, GpioOut.class, GpioChip.class)) {
      server.engine().monitor().onEvent(events::add);
      server.service("pi", new GpioChip("/dev/gpiochip0"));
      server.node("button", "gpio-in", Map.of("chip", "pi", "line", 22)).toSink("button", "out");
      server.deploy();
      server.engine().monitor().awaitTriggersListening();
      assertThat(server.engine().monitor().listening("button")).isTrue();

      server.node("lamp", "gpio-out", Map.of("chip", "pi", "line", 22));
      server.deploy();
      String refusal = awaitRefusal(server, events);
      assertThat(refusal)
          .contains("Line 22 (header pin 15) is already used by node 'button'");
      for (int i = 0; i < 100; i++) {
        var lamp =
            server.engine().monitor().status(null, null).stream()
                .filter(r -> r.nodeId().equals("lamp"))
                .findFirst();
        if (lamp.isPresent() && lamp.get().status() == NodeStatus.HARD_FAILED) break;
        Thread.sleep(50);
      }
      assertThat(server.engine().monitor().listening("button"))
          .as("the first keeps its line")
          .isTrue();
      assertThat(MockBackend.input(22)).isNotNull();
    }
    assertThat(Devices.openDevices()).isZero();
  }
}
