// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.Engine;
import com.modcron.engine.NodeTypeInfo;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** What the configuration window and bots see of GPIO In, GPIO Out and the GPIO chip service. */
class CatalogueTest {

  /** A bare "message": not "Modcron message", and not part of a name. */
  static final Pattern BARE_MESSAGE =
      Pattern.compile("(?i)(?<!modcron )(?<![-._])\\bmessages?\\b(?![-._:]|Id)");

  static List<NodeTypeInfo> load() {
    Engine engine =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(GpioIn.class, GpioOut.class, GpioChip.class)
            .build();
    engine.start();
    try {
      return engine.monitor().nodeTypes();
    } finally {
      engine.shutdown(Duration.ZERO);
    }
  }

  @Test
  void everyTypeIsDescribedAndEveryFieldHasHelp() {
    List<NodeTypeInfo> types = load();
    assertThat(types).extracting(NodeTypeInfo::id).containsExactlyInAnyOrder("gpio-in", "gpio-out");
    for (NodeTypeInfo t : types) {
      assertThat(t.category()).as(t.id()).isEqualTo("hardware");
      assertThat(t.icon()).as(t.id()).isNotBlank();
      assertThat(t.description()).as(t.id()).isNotBlank();
      assertThat(BARE_MESSAGE.matcher(t.description()).find())
          .as(t.id() + " says Modcron message")
          .isFalse();
      var chip = t.fields().stream().filter(f -> f.name().equals("chip")).findFirst().orElseThrow();
      assertThat(chip.kind()).isEqualTo("service");
      assertThat(chip.serviceType()).isEqualTo("gpio-chip");
      assertThat(chip.required()).isTrue();
      var line = t.fields().stream().filter(f -> f.name().equals("line")).findFirst().orElseThrow();
      assertThat(line.help()).contains("BCM").contains("11 (17)");
      for (var f : t.fields()) {
        assertThat(f.label()).as(t.id() + "." + f.name()).isNotBlank();
        assertThat(f.help()).as(t.id() + "." + f.name()).isNotBlank();
        assertThat(BARE_MESSAGE.matcher(f.help()).find())
            .as(t.id() + "." + f.name() + " says Modcron message")
            .isFalse();
      }
    }
  }

  @Test
  void gpioInIsATriggerAndGpioOutIsNotSafeToSimulate() {
    List<NodeTypeInfo> types = load();
    NodeTypeInfo in =
        types.stream().filter(t -> t.id().equals("gpio-in")).findFirst().orElseThrow();
    assertThat(in.kind()).isEqualTo("trigger");
    assertThat(in.triggerable()).isFalse();
    NodeTypeInfo out =
        types.stream().filter(t -> t.id().equals("gpio-out")).findFirst().orElseThrow();
    assertThat(out.simulateSafe()).isFalse();
    assertThat(out.description()).contains("Not safe to simulate");
  }

  @Test
  void theServiceDefaultsToTheRaspberryPiHeader() {
    Engine engine = Engine.builder().classPathNodeTypes(false).nodeTypes(GpioChip.class).build();
    engine.start();
    try {
      var s =
          engine.monitor().serviceTypes().stream()
              .filter(x -> x.id().equals("gpio-chip"))
              .findFirst()
              .orElseThrow();
      assertThat(s.fields()).extracting("name").containsExactly("device");
      assertThat(s.fields().get(0).defaultValue().asString()).isEqualTo("/dev/gpiochip0");
    } finally {
      engine.shutdown(Duration.ZERO);
    }
    assertThat(new GpioChip(null).number()).isZero();
    assertThat(new GpioChip(" /dev/gpiochip4 ").number()).isEqualTo(4);
    assertThat(new GpioChip("/dev/spidev0.0").problem()).contains("is not a GPIO chip's device");
  }
}
