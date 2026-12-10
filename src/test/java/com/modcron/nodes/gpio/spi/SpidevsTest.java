// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.nodes.gpio.device.Errno;
import com.pi4j.Pi4J;
import com.pi4j.context.Context;
import com.pi4j.io.spi.SpiConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The plugin's own SPI provider, through the real FFM bindings, on any machine: a device
 * that cannot be opened is said in words and can be tried again in the same context (nothing is
 * left reserved in Pi4J's registry).
 */
class SpidevsTest {

  static Context context(com.pi4j.provider.Provider provider) {
    return Pi4J.newContextBuilder()
        .noAutoDetect()
        .noAutoInject()
        .disableShutdownHook()
        .add(provider)
        .build();
  }

  @Test
  void anSpiDeviceThatCannotBeOpenedCanBeTriedAgainInTheSameContext() {
    assertThat(Files.exists(Path.of("/dev/spidev6.15"))).isFalse();
    Context context = context(new Spidevs());
    try {
      for (int i = 0; i < 3; i++) {
        SpiConfig config =
            SpiConfig.newBuilder(context)
                .id("spi-" + i)
                .bus(6)
                .channel(15)
                .mode(0)
                .baud(1_000_000)
                .build();
        assertThatThrownBy(() -> context.spi().create(config))
            .satisfies(
                e ->
                    assertThat(Errno.words(e, "open", "/dev/spidev6.15"))
                        .contains("no longer there")
                        .doesNotContain("already exists"));
      }
    } finally {
      context.shutdown();
    }
  }
}
