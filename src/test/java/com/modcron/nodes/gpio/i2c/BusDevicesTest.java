// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.i2c;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.nodes.gpio.device.Errno;
import com.pi4j.Pi4J;
import com.pi4j.context.Context;
import com.pi4j.io.i2c.I2CConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The plugin's own I2C provider, through the real FFM bindings, on any machine: a device
 * that cannot be opened is said in words and can be tried again in the same context (nothing is
 * left reserved in Pi4J's registry).
 */
class BusDevicesTest {

  static Context context(com.pi4j.provider.Provider provider) {
    return Pi4J.newContextBuilder()
        .noAutoDetect()
        .noAutoInject()
        .disableShutdownHook()
        .add(provider)
        .build();
  }

  @Test
  void anI2cBusThatCannotBeOpenedCanBeTriedAgainInTheSameContext() {
    assertThat(Files.exists(Path.of("/dev/i2c-250"))).isFalse();
    Context context = context(new BusDevices());
    try {
      for (int i = 0; i < 3; i++) {
        I2CConfig config =
            I2CConfig.newBuilder(context).id("i2c-" + i).bus(250).device(0x1a).build();
        assertThatThrownBy(() -> context.i2c().create(config))
            .satisfies(
                e ->
                    assertThat(Errno.words(e, "open", "/dev/i2c-250"))
                        .contains("no longer there")
                        .doesNotContain("already exists"));
      }
    } finally {
      context.shutdown();
    }
  }


  @Test
  void theAdaptersFunctionsAreAskedThroughTheRealBindings() {
    // /dev/null is no I2C adapter: the kernel answers ENOTTY to I2C_FUNCS, and that must reach
    // the words, never a failure of the call itself
    assertThatThrownBy(() -> BusTransfers.open("/dev/null"))
        .satisfies(
            e ->
                assertThat(Errno.words(e, "open", "/dev/null"))
                    .isEqualTo(
                        "Could not open /dev/null: the device does not support this (is it the"
                            + " right kind of device?)."));
  }

  @Test
  void aTransferGoesThroughTheRealBindings() {
    var files = new com.pi4j.plugin.ffm.common.file.FileDescriptorNative();
    int fd =
        files.open(
            "/dev/null",
            com.pi4j.plugin.ffm.common.file.FileFlag.O_RDWR
                | com.pi4j.plugin.ffm.common.file.FileFlag.O_CLOEXEC);
    try {
      assertThatThrownBy(() -> BusTransfers.transfer(fd, "/dev/null", 0x1a, new byte[] {1}, 2))
          .satisfies(
              e ->
                  assertThat(Errno.words(e, "read from", "/dev/null"))
                      .isEqualTo(
                          "Could not read from /dev/null: the device does not support this (is it"
                              + " the right kind of device?)."));
    } finally {
      BusTransfers.close(fd);
    }
  }
}
