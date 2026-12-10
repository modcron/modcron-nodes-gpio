// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.node.NodeInfo;
import com.modcron.node.TriggerDisabled;
import com.modcron.node.TriggerHost;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.MockBackend;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * A GPIO In whose node the engine stops while it starts: the stop passes through its start, no
 * alarm is raised and nothing is left holding the line.
 */
class StopDuringStartTest {

  @Test
  @SuppressWarnings("unchecked")
  void aStopDuringStartPassesThroughWithNoAlarmAndNothingHeld() {
    MockBackend.reset();
    List<String> calls = new CopyOnWriteArrayList<>();
    GpioIn.Config config = new GpioIn.Config("pi", 17, null, null, null, null);
    TriggerHost<GpioIn.Config> host =
        (TriggerHost<GpioIn.Config>)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {TriggerHost.class},
                (proxy, method, args) -> {
                  calls.add(method.getName());
                  return switch (method.getName()) {
                    case "config" -> config;
                    case "node" -> new NodeInfo("node", "In", "gpio-in", "f", "F", "ns", "NS");
                    // the engine stopped this instance while it was starting
                    case "service" -> throw new TriggerDisabled("stopped");
                    case "alarm", "clearAlarm" -> null;
                    default -> throw new AssertionError("not expected during start: " + method);
                  };
                });
    assertThatThrownBy(() -> new GpioIn().start(host)).isInstanceOf(TriggerDisabled.class);
    assertThat(calls).doesNotContain("alarm", "schedule");
    assertThat(Devices.openDevices()).isZero();
  }
}
