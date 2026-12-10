// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.nodes.gpio.device.Errno;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The plugin's own line requests, through the real FFM bindings, on any machine: a device that is
 * no GPIO chip, and one that is not there, are refused in the kernel's words. (The real chip is
 * tried on a Raspberry Pi.)
 */
class LineRequestsTest {

  @Test
  void aDeviceThatIsNoGpioChipIsRefusedInWords() {
    assertThatThrownBy(() -> LineRequests.input("/dev/null", 17, 0))
        .satisfies(e -> {
          assertThat(Errno.of(e)).isEqualTo(Errno.ENOTTY);
          assertThat(Errno.words(e, "listen to", "line 17 of /dev/null"))
              .isEqualTo(
                  "Could not listen to line 17 of /dev/null: the device does not support this (is"
                      + " it the right kind of device?).");
        });
  }

  @Test
  void aDeviceThatIsNotThereIsRefusedInWords() {
    assertThat(Files.exists(Path.of("/dev/gpiochip99"))).isFalse();
    assertThatThrownBy(() -> LineRequests.output("/dev/gpiochip99", 4, true))
        .satisfies(e ->
            assertThat(Errno.words(e, "open", "line 4 of /dev/gpiochip99"))
                .contains("no longer there"));
  }

  @Test
  void aLineThatFailedToOpenCanBeTriedAgainInTheSameContext() {
    assertThat(Files.exists(Path.of("/dev/gpiochip7"))).isFalse();
    var context =
        com.pi4j.Pi4J.newContextBuilder()
            .noAutoDetect()
            .noAutoInject()
            .disableShutdownHook()
            .add(new LineInputs(), new LineOutputs())
            .build();
    try {
      for (int i = 0; i < 3; i++) {
        var in =
            com.pi4j.io.gpio.digital.DigitalInputConfig.newBuilder(context)
                .id("in-" + i)
                .bcm(24)
                .bus(7)
                .build();
        assertThatThrownBy(() -> context.din().create(in))
            .satisfies(e ->
                assertThat(Errno.words(e, "listen to", "line 24"))
                    .contains("no longer there")
                    .doesNotContain("already exists"));
        var out =
            com.pi4j.io.gpio.digital.DigitalOutputConfig.newBuilder(context)
                .id("out-" + i)
                .bcm(24)
                .bus(7)
                .build();
        assertThatThrownBy(() -> context.dout().create(out))
            .satisfies(e ->
                assertThat(Errno.words(e, "open", "line 24")).doesNotContain("already exists"));
      }
    } finally {
      context.shutdown();
    }
  }
}
