// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.bus;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import com.modcron.node.Message;
import com.modcron.nodes.gpio.device.Backend;
import com.modcron.nodes.gpio.device.MockBackend;
import com.modcron.nodes.gpio.i2c.I2cBus;
import com.modcron.nodes.gpio.i2c.I2cWrite;
import com.modcron.nodes.gpio.spi.SpiDevice;
import com.modcron.nodes.gpio.spi.SpiTransfer;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The smallest server Modcron is made for (a 128 MB heap): an SPI Transfer and an I2C Write at
 * once, each sent Modcron messages at its limit (4096 bytes a transfer) as fast as they are taken.
 * Every Modcron message is handled or refused in words, and the server never exits.
 */
class BusLimitTest {

  @Test
  void twoBusNodesAtTheirLimitAtTheSmallestHeap() throws Exception {
    SmallHeap.Result r = SmallHeap.run(TwoAtTheLimit.class);
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
    assertThat(r.output()).contains("spi handled 600").contains("i2c handled 600");
    r.output()
        .lines()
        .filter(l -> l.contains(" handled "))
        .forEach(l -> System.out.println("BusLimitTest: " + l));
  }

  /** Run in a JVM of its own at -Xmx128m by {@link SmallHeap}. */
  public static final class TwoAtTheLimit {

    static final int MESSAGES = 600;
    static final int BYTES = 4096;

    public static void main(String[] args) throws Exception {
      System.setProperty(Backend.TEST_BACKEND, MockBackend.class.getName());
      String hex = "a5".repeat(BYTES);
      AtomicInteger failed = new AtomicInteger();
      try (NodeHarness spi =
              NodeHarness.of(SpiTransfer.class)
                  .smallestServer()
                  .service("dev", new SpiDevice(0, 0, 0, 1_000_000))
                  .config(Map.of("device", "dev", "form", "attachment"))
                  .start();
          NodeHarness i2c =
              NodeHarness.of(I2cWrite.class)
                  .smallestServer()
                  .service("bus", new I2cBus(1))
                  .config(Map.of("bus", "bus", "address", "0x50"))
                  .start()) {
        Thread a = Thread.ofPlatform().start(() -> feed("spi", spi, hex, failed));
        Thread b = Thread.ofPlatform().start(() -> feed("i2c", i2c, hex.substring(2), failed));
        a.join();
        b.join();
      }
      System.exit(failed.get() == 0 ? 0 : 1);
    }

    static void feed(String name, NodeHarness h, String hex, AtomicInteger failed) {
      int handled = 0;
      int refused = 0;
      for (int i = 0; i < MESSAGES; i++) {
        h.send("\"" + hex + "\"");
        Message out = h.poll("out", Duration.ofSeconds(10));
        if (out != null) {
          handled++;
        } else {
          Message error = h.poll("error", Duration.ofSeconds(1));
          if (error != null && error.error() != null && !error.error().what().isBlank()) refused++;
          else failed.incrementAndGet();
        }
      }
      System.out.println(name + " handled " + handled + ", refused in words " + refused);
    }
  }
}
