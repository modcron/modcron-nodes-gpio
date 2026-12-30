// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.node.NodeInfo;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The claim registry: one context per device, one node per key, turns shared on a device. */
class DevicesTest {

  static final Device BUS = new Device("/dev/i2c-1", "I2C bus", List::of);
  static final Device OTHER = new Device("/dev/i2c-3", "I2C bus", List::of);

  static NodeInfo node(String id) {
    return new NodeInfo(id, id, "test", "f", "Flow", "default", "Default");
  }

  @BeforeEach
  void fresh() {
    MockBackend.reset();
  }

  @Test
  void claimsOnOneDeviceShareItsContextAndItsTurns() throws Exception {
    try (Claim a = Devices.claim(BUS, "0x48", "address 0x48", node("a"));
        Claim b = Devices.claim(BUS, "0x76", "address 0x76", node("b"));
        Claim c = Devices.claim(OTHER, "0x48", "address 0x48", node("c"))) {
      assertThat(a.context()).isSameAs(b.context());
      assertThat(a.turns()).isSameAs(b.turns());
      assertThat(c.turns()).isNotSameAs(a.turns());
      assertThat(MockBackend.opens).isEqualTo(2);
      assertThatThrownBy(() -> Devices.claim(BUS, "0x48", "address 0x48", node("d")))
          .isInstanceOf(ClaimRefused.class)
          .hasMessage(
              "Address 0x48 is already used by node 'a': pick another, or remove one node. Only"
                  + " one node may use it. Device /dev/i2c-1, used in flow 'Flow'.");
    }
    assertThat(Devices.openDevices()).isZero();
  }

  @Test
  void aHolderWithoutAFlowNameLeavesTheFlowOutOfTheRefusal() throws Exception {
    for (String flow : new String[] {null, " "}) {
      NodeInfo holder = new NodeInfo("a", "a", "test", "f", flow, "default", "Default");
      try (Claim a = Devices.claim(BUS, "0x48", "address 0x48", holder)) {
        assertThatThrownBy(() -> Devices.claim(BUS, "0x48", "address 0x48", node("d")))
            .as("flow name '%s'", flow)
            .hasMessageEndingWith(" Device /dev/i2c-1.");
      }
    }
    assertThat(Devices.openDevices()).isZero();
  }

  @Test
  void theSameNodeClaimingAgainTakesItOver() throws Exception {
    Claim old = Devices.claim(BUS, "0x48", "address 0x48", node("a"));
    try (Claim again = Devices.claim(BUS, "0x48", "address 0x48", node("a"))) {
      old.close(); // a stale instance letting go late does not take the newer one's claim
      assertThat(Devices.openDevices()).isEqualTo(1);
      assertThat(again.context()).isNotNull();
    }
    assertThat(Devices.openDevices()).isZero();
  }
}
