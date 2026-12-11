// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.Engine;
import com.modcron.engine.NodeTypeInfo;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** What the configuration window and bots see of Shift Out. */
class ShiftOutCatalogueTest {

  static NodeTypeInfo load() {
    Engine engine =
        Engine.builder().classPathNodeTypes(false).nodeTypes(ShiftOut.class, GpioChip.class).build();
    engine.start();
    try {
      return engine.monitor().nodeTypes().stream()
          .filter(t -> t.id().equals("shift-out"))
          .findFirst()
          .orElseThrow();
    } finally {
      engine.shutdown(Duration.ZERO);
    }
  }

  @Test
  void itIsDescribedAndEveryFieldHasHelpInTheWordsOfTheOtherGpioNodes() {
    NodeTypeInfo t = load();
    assertThat(t.name()).isEqualTo("Shift Out");
    assertThat(t.category()).isEqualTo("gpio");
    assertThat(t.icon()).isNotBlank();
    assertThat(t.simulateSafe()).isFalse();
    assertThat(t.description())
        .contains("Not safe to simulate")
        .contains("4096 bytes")
        .contains("10 seconds")
        .contains("keep those levels");
    assertThat(CatalogueTest.BARE_MESSAGE.matcher(t.description()).find()).isFalse();
    assertThat(t.fields())
        .extracting("name")
        .containsExactly(
            "chip", "dataLine", "clockLine", "latchLine", "latchPulse", "bitOrder", "clockIdle",
            "bitRate", "source", "dataPath", "attachment", "bytes", "resultPath");
    for (var f : t.fields()) {
      assertThat(f.label()).as(f.name()).isNotBlank();
      assertThat(f.help()).as(f.name()).isNotBlank();
      assertThat(CatalogueTest.BARE_MESSAGE.matcher(f.help()).find())
          .as(f.name() + " says Modcron message")
          .isFalse();
    }
    var chip = t.fields().stream().filter(f -> f.name().equals("chip")).findFirst().orElseThrow();
    assertThat(chip.serviceType()).isEqualTo("gpio-chip");
    assertThat(chip.required()).isTrue();
    for (String line : new String[] {"dataLine", "clockLine", "latchLine"}) {
      var f = t.fields().stream().filter(x -> x.name().equals(line)).findFirst().orElseThrow();
      assertThat(f.help()).as(line).contains("BCM").contains("11 (17)");
    }
    var rate = t.fields().stream().filter(f -> f.name().equals("bitRate")).findFirst().orElseThrow();
    assertThat(rate.help()).contains("1,000,000").contains("rate reached");
    assertThat(t.outputs()).extracting("name").contains("out");
  }
}
