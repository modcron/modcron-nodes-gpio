// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.spi;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.LogQuery;
import com.modcron.kit.testing.SmallServer;
import com.modcron.node.Message;
import com.modcron.nodes.gpio.bus.MockIo;
import com.modcron.nodes.gpio.bus.Shared;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.MockBackend;
import com.modcron.testing.NodeHarness;
import com.pi4j.plugin.mock.provider.spi.MockSpi;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** SPI Transfer against Pi4J's mock provider, in a real engine. */
class SpiTransferTest {

  static final String DEVICE = "/dev/spidev0.0";

  @BeforeEach
  void fresh() {
    MockBackend.reset();
  }

  @AfterEach
  void nothingLeftOpen() {
    assertThat(Devices.openDevices()).as("devices left open").isZero();
    assertThat(Shared.open()).as("shared IOs left open").isZero();
  }

  static NodeHarness.Builder transfer(Map<String, ?> extra) {
    Map<String, Object> config = new HashMap<>(Map.of("device", "adc"));
    config.putAll(extra);
    return NodeHarness.of(SpiTransfer.class)
        .service("adc", new SpiDevice(0, 0, 3, 2_000_000))
        .config(config);
  }

  @Test
  void fullDuplexAsManyBytesComeBackAsGoOut() {
    try (NodeHarness h =
        transfer(Map.of("form", "hex text", "resultPath", "payload.back", "dataPath", "payload.out"))
            .start()) {
      MockSpi spi = MockIo.one(MockSpi.class);
      spi.write(new byte[] {(byte) 0xaa, (byte) 0xbb}, 0, 2); // what the device will answer
      h.send("{\"out\": [1, 2]}");
      assertThat(h.next("out").payload().get("back").asString()).isEqualTo("aa bb");
      assertThat(spi.readEntireMockBuffer()).containsExactly(1, 2); // what was sent
    }
  }

  @Test
  void fixedBytesAndAnAttachmentOut() {
    try (NodeHarness h =
        transfer(
                Map.of(
                    "source", "fixed (hex)",
                    "bytes", "9f 00 00",
                    "form", "attachment",
                    "resultAttachment", "id"))
            .start()) {
      MockSpi spi = MockIo.one(MockSpi.class);
      spi.write(new byte[] {0, (byte) 0xef, 0x40}, 0, 3);
      h.send("{}");
      Message out = h.next("out");
      assertThat(out.attachments().get("id").copyBytes()).containsExactly(0, 0xef, 0x40);
      assertThat(spi.readEntireMockBuffer()).containsExactly(0x9f, 0, 0);
    }
  }

  @Test
  void tooManyBytesOrNoneAreRefusedInWords() {
    try (NodeHarness h = transfer(Map.of()).start()) {
      h.send("[]");
      assertThat(h.nextError().error().what())
          .isEqualTo("Nothing to send: an SPI transfer takes 1 byte or more.");
      h.send("\"" + "00".repeat(SpiTransfer.MAX_BYTES + 1) + "\"");
      assertThat(h.nextError().error().what())
          .isEqualTo("4097 bytes is more than one SPI transfer takes: at most 4096 bytes at a time.");
    }
  }

  @Test
  void simulatedItSendsNothing() {
    try (NodeHarness h = transfer(Map.of()).simulating(true).start()) {
      h.send("[1, 2]");
      assertThat(h.next("out").payload().toString()).isEqualTo("[1,2]");
      assertThat(h.log())
          .anySatisfy(
              l ->
                  assertThat(l)
                      .contains(
                          "Simulated: would send 01 02 to /dev/spidev0.0 (mode 3, 2000000 Hz);"
                              + " the device was left alone."));
    }
    assertThat(MockBackend.opens).isZero();
  }

  @Test
  void aDeviceThatIsNotThereRaisesTheAlarmAndEachModcronMessageTriesAgain() {
    MockBackend.gone(DEVICE, true);
    try (NodeHarness h = transfer(Map.of()).start()) {
      assertThat(h.awaitAlarm().text())
          .startsWith("Not reaching /dev/spidev0.0: There is no SPI device /dev/spidev0.0");
      h.send("[1]");
      assertThat(h.nextError().error().what()).contains("There is no SPI device /dev/spidev0.0");
      MockBackend.gone(DEVICE, false);
      h.send("[1]");
      assertThat(h.next("out").payload().toString()).isEqualTo("[0]");
      assertThat(h.alarm()).isNull();
    }
  }

  @Test
  void twoServicesWithOtherSettingsForOneDeviceAreAMistakeSaidInWords() throws Exception {
    try (SmallServer server = SmallServer.start(SpiTransfer.class, SpiDevice.class)) {
      server.service("slow", new SpiDevice(0, 0, 0, 100_000));
      server.service("fast", new SpiDevice(0, 0, 0, 8_000_000));
      server.node("a", "spi-transfer", Map.of("device", "slow"));
      server.node("b", "spi-transfer", Map.of("device", "slow"));
      server.node("c", "spi-transfer", Map.of("device", "fast"));
      server.deploy();
      String refusal = null;
      for (int i = 0; i < 100 && refusal == null; i++) {
        for (var l : server.engine().operate().log(LogQuery.all(1000))) {
          if (l.text().contains("is already used by node")) refusal = l.text();
        }
        Thread.sleep(50);
      }
      // whichever started first keeps the device; the other settings are refused, naming it
      assertThat(refusal)
          .containsPattern(
              "The SPI device is already used by node '[abc]' with other settings: give every"
                  + " node the same ones\\. One device is wired there, so use one service\\. It has"
                  + " mode 0 at \\d+ Hz; this node asks for mode 0 at \\d+ Hz\\. Device"
                  + " /dev/spidev0.0\\.");
    }
  }
}
