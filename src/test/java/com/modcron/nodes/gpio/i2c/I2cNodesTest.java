// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.i2c;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Configs;
import com.modcron.node.Message;
import com.modcron.node.NodeInfo;
import com.modcron.node.Problem;
import com.modcron.nodes.gpio.device.Backend;
import com.modcron.nodes.gpio.device.Device;
import com.pi4j.io.i2c.I2C;
import com.pi4j.io.i2c.I2CConfig;
import com.modcron.nodes.gpio.bus.MockIo;
import com.modcron.nodes.gpio.bus.Shared;
import com.modcron.nodes.gpio.device.Devices;
import com.modcron.nodes.gpio.device.MockBackend;
import com.modcron.testing.NodeHarness;
import com.modcron.kit.testing.SmallServer;
import com.modcron.node.NodeStatus;
import com.pi4j.plugin.mock.provider.i2c.MockI2C;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** I2C Read and I2C Write against Pi4J's mock provider, in a real engine. */
class I2cNodesTest {

  static final String BUS = "/dev/i2c-1";

  @BeforeEach
  void fresh() {
    MockBackend.reset();
  }

  @AfterEach
  void nothingLeftOpen() {
    assertThat(Devices.openDevices()).as("devices left open").isZero();
    assertThat(Shared.open()).as("shared IOs left open").isZero();
  }

  static NodeHarness.Builder read(Map<String, ?> extra) {
    Map<String, Object> config = new HashMap<>(Map.of("bus", "pi", "address", "0x1a"));
    config.putAll(extra);
    return NodeHarness.of(I2cRead.class).service("pi", new I2cBus(1)).config(config);
  }

  static NodeHarness.Builder write(Map<String, ?> extra) {
    Map<String, Object> config = new HashMap<>(Map.of("bus", "pi", "address", "0x1a"));
    config.putAll(extra);
    return NodeHarness.of(I2cWrite.class).service("pi", new I2cBus(1)).config(config);
  }

  @Test
  void readsARegisterIntoTheModcronMessageAsAnArray() {
    try (NodeHarness h = read(Map.of("register", "0x80", "length", 2)).start()) {
      MockI2C device = MockIo.one(MockI2C.class);
      assertThat(device.device()).isEqualTo(0x1a);
      assertThat(device.bus()).isEqualTo(1);
      device.writeRegister(0x80, new byte[] {0x37, (byte) 0xff}, 0, 2);
      h.send("{}");
      assertThat(h.next("out").payload().toString()).isEqualTo("[55,255]");
    }
  }

  @Test
  void readsAsHexOrAsAnAttachmentAndTheRegisterMayComeFromTheModcronMessage() {
    try (NodeHarness h =
        read(
                Map.of(
                    "register", "{{payload.reg}}",
                    "form", "hex text",
                    "resultPath", "payload.got"))
            .start()) {
      MockI2C device = MockIo.one(MockI2C.class);
      device.writeRegister(0x10, (byte) 0x1a);
      h.send("{\"reg\": \"0x10\"}");
      assertThat(h.next("out").payload().get("got").asString()).isEqualTo("1a");
    }
    MockBackend.reset();
    try (NodeHarness h =
        read(Map.of("register", "16", "length", 3, "form", "attachment", "attachment", "raw"))
            .start()) {
      MockI2C device = MockIo.one(MockI2C.class);
      device.writeRegister(16, new byte[] {1, 2, 3}, 0, 3);
      h.send("{}");
      Message out = h.next("out");
      assertThat(out.attachments().get("raw").copyBytes()).containsExactly(1, 2, 3);
      assertThat(out.attachments().get("raw").contentType()).isEqualTo("application/octet-stream");
    }
  }

  @Test
  void aDeviceThatGivesFewerBytesThanAskedSendsToTheErrorOutputInWords() {
    try (NodeHarness h = read(Map.of("register", "0x80", "length", 2)).start()) {
      MockIo.one(MockI2C.class).writeRegister(0x80, (byte) 1);
      h.send("{}");
      assertThat(h.nextError().error().what())
          .isEqualTo("The device at 0x1a on /dev/i2c-1 gave 1 of the 2 bytes asked for.");
    }
  }

  @Test
  void writesBytesFromAnArrayHexTextAnAttachmentOrFixedAfterTheRegister() {
    try (NodeHarness h = write(Map.of("register", "0x80")).start()) {
      MockI2C device = MockIo.one(MockI2C.class);
      h.send("[1, 2, 255]");
      assertThat(h.next("out").payload().toString()).isEqualTo("[1,2,255]");
      h.send("\"0x0a,0x0b\"");
      h.next("out");
      byte[] got = new byte[5];
      assertThat(device.readRegister(0x80, got, 0, 5)).isEqualTo(5);
      assertThat(got).containsExactly(1, 2, 255, 10, 11);
    }
    MockBackend.reset();
    try (NodeHarness h =
        write(Map.of("source", "an attachment", "attachment", "data")).start()) {
      MockI2C device = MockIo.one(MockI2C.class);
      h.send(h.message("{}").withAttachment("data", "application/octet-stream", new byte[] {7, 8}));
      h.next("out");
      byte[] got = new byte[2];
      assertThat(device.read(got, 0, 2)).isEqualTo(2);
      assertThat(got).containsExactly(7, 8);
    }
    MockBackend.reset();
    try (NodeHarness h =
        write(Map.of("source", "fixed (hex)", "bytes", "64", "register", "0x80")).start()) {
      MockI2C device = MockIo.one(MockI2C.class);
      h.send("{}");
      h.next("out");
      assertThat(device.readRegister(0x80)).isEqualTo(100);
    }
  }

  @Test
  void bytesThatAreNotBytesOrTooManyAreRefusedInWords() {
    try (NodeHarness h = write(Map.of()).start()) {
      h.send("[1, 256]");
      assertThat(h.nextError().error().what())
          .isEqualTo(
              "Item 1 at payload is 256, not a byte: each item is a whole number from 0 to 255.");
      h.send("\"zz\"");
      assertThat(h.nextError().error().what()).startsWith("Not hex bytes in the text at payload");
      h.send("{\"x\": 1}");
      assertThat(h.nextError().error().what()).startsWith("Not bytes at payload");
      h.send("[" + "1,".repeat(Link.MAX_BYTES) + "1]");
      assertThat(h.nextError().error().what())
          .isEqualTo("4097 bytes is more than one I2C transfer takes: at most 4096 bytes at a time.");
      h.send("{}");
      assertThat(h.nextError().error().what()).startsWith("Not bytes at payload: {}.");
    }
    try (NodeHarness h = write(Map.of("source", "an attachment", "attachment", "data")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .isEqualTo(
              "The Modcron message has no attachment 'data'. The bytes for the I2C transfer come"
                  + " from it.");
    }
  }

  @Test
  void simulatedItLeavesTheBusAloneAndSaysWhatItWouldDo() {
    try (NodeHarness h = read(Map.of("register", "0x80")).simulating(true).start()) {
      h.send("{\"a\": 1}");
      assertThat(h.next("out").payload().toString()).isEqualTo("{\"a\":1}");
      assertThat(h.log())
          .anySatisfy(
              l ->
                  assertThat(l)
                      .contains(
                          "Simulated: would read 1 byte from 0x1a on /dev/i2c-1 at register 0x80;"
                              + " the bus was left alone."));
    }
    try (NodeHarness h = write(Map.of("register", "0x80")).simulating(true).start()) {
      h.send("[5]");
      h.next("out");
      assertThat(h.log())
          .anySatisfy(
              l -> assertThat(l).contains("Simulated: would write 05 to 0x1a on /dev/i2c-1"));
    }
    assertThat(MockBackend.opens).isZero();
  }

  @Test
  void aBusThatIsNotThereRaisesTheAlarmAndEachModcronMessageTriesAgain() {
    MockBackend.gone(BUS, true);
    try (NodeHarness h = read(Map.of("register", "0x80")).start()) {
      assertThat(h.awaitAlarm().text())
          .startsWith("Not reaching 0x1a on /dev/i2c-1: There is no I2C bus /dev/i2c-1");
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("There is no I2C bus /dev/i2c-1");
      MockBackend.gone(BUS, false);
      h.send("{}");
      MockIo.one(MockI2C.class); // opened by that Modcron message, which found no data
      assertThat(h.nextError().error().what()).contains("gave 0 of the 1 bytes");
      assertThat(h.alarm()).isNull();
    }
  }

  @Test
  void twoNodesShareABusAndAnAddressWithoutRefusingEachOther() throws Exception {
    try (SmallServer server = SmallServer.start(I2cRead.class, I2cWrite.class, I2cBus.class)) {
      server.service("pi", new I2cBus(1));
      server.node("set", "i2c-write", Map.of("bus", "pi", "address", "0x1a", "register", "0x80"));
      server.node("get", "i2c-read", Map.of("bus", "pi", "address", "0x1a", "register", "0x80"));
      server.deploy();
      MockIo.one(MockI2C.class); // one device at one address: the nodes share it
      Thread.sleep(200);
      assertThat(MockIo.all(MockI2C.class))
          .as(server.engine().operate().log(com.modcron.engine.LogQuery.all(100)).toString())
          .hasSize(1);
      assertThat(Devices.openDevices()).isEqualTo(1);
      assertThat(server.engine().monitor().status(null, null).stream().filter(st -> st.nodeId().equals("set") || st.nodeId().equals("get")).toList())
          .allSatisfy(st -> assertThat(st.status()).isEqualTo(NodeStatus.ENABLED));
    }
  }

  @Test
  void theSharedDeviceOutlivesTheNodeThatMadeItUntilTheLastOneLeaves() throws Exception {
    Device bus = new I2cBus(1).device();
    NodeInfo first = new NodeInfo("first", "First", "i2c-read", "f", "Flow", "ns", "ns");
    NodeInfo second = new NodeInfo("second", "Second", "i2c-read", "f", "Flow", "ns", "ns");
    Shared.Maker<I2C> maker =
        claim ->
            claim
                .context()
                .i2c()
                .create(
                    I2CConfig.newBuilder(claim.context())
                        .id(claim.ioId())
                        .bus(1)
                        .device(0x1a)
                        .build());
    I2C a = Shared.join(bus, "address 0x1a", "the device at 0x1a", first, "", maker);
    I2C b = Shared.join(bus, "address 0x1a", "the device at 0x1a", second, "", maker);
    assertThat(b).isSameAs(a);
    Shared.leave(bus, "address 0x1a", "first"); // the node that made it stops
    assertThat(Devices.openDevices()).isEqualTo(1);
    a.writeRegister(0x80, (byte) 9);
    assertThat(b.readRegister(0x80)).as("the second still reads").isEqualTo(9);
    Shared.leave(bus, "address 0x1a", "second");
    assertThat(Devices.openDevices()).isZero();
    assertThat(Shared.open()).isZero();
  }

  @Test
  void aWriteThatBreaksOffSaysItMayHaveReachedTheDevice() {
    String before = System.getProperty(Backend.TEST_BACKEND);
    System.setProperty(Backend.TEST_BACKEND, FailingWritesBackend.class.getName());
    try (NodeHarness h = write(Map.of("register", "0x80")).start()) {
      h.send("[1, 2]");
      assertThat(h.nextError().error().what())
          .isEqualTo(
              "Could not write to the device at 0x1a of /dev/i2c-1: Remote I/O error (error 121)."
                  + " Some or all of the bytes may have reached the device before it failed:"
                  + " check the device before sending them again.");
    } finally {
      System.setProperty(Backend.TEST_BACKEND, before);
    }
  }

  @Test
  void aBusNumberThatIsNoBusRefusesTheStartWithWordsInTheLog() throws Exception {
    try (SmallServer server = SmallServer.start(I2cRead.class, I2cBus.class)) {
      server.service("odd", new I2cBus(300));
      server.node("get", "i2c-read", Map.of("bus", "odd", "address", "0x1a"));
      server.deploy();
      String said = null;
      for (int i = 0; i < 100 && said == null; i++) {
        for (var l : server.engine().operate().log(com.modcron.engine.LogQuery.all(1000))) {
          if (l.text().contains("Not starting.")) said = l.text();
        }
        Thread.sleep(50);
      }
      assertThat(said)
          .isEqualTo(
              "Bus 300 is not an I2C bus number: it is N in /dev/i2c-N, such as 1. Not starting.");
      assertThat(MockBackend.opens).isZero();
    }
  }

  @Test
  void settingsAreCheckedInWords() {
    List<Problem> p =
        new I2cRead()
            .validate(
                Configs.build(
                    I2cRead.Config.class,
                    Map.of("bus", "pi", "address", "0x78", "register", "0x12345", "length", 0)),
                null);
    assertThat(p)
        .extracting(Problem::message)
        .containsExactly(
            "Address 0x78 is outside 0x03 to 0x77, the addresses I2C devices have (7-bit; the"
                + " others are reserved).",
            "Register 0x12345 is more than two bytes: a register is 0 to 0xffff (65535).",
            "Read 1 to 4096 bytes in one transfer, not 0.");
    assertThat(
            new I2cWrite()
                .validate(
                    Configs.build(
                        I2cWrite.Config.class,
                        Map.of("bus", "pi", "address", "x1a", "source", "fixed (hex)", "bytes", "0g")),
                    null))
        .extracting(Problem::message)
        .containsExactly(
            "'x1a' is not an address: write it in hex with 0x (0x1a) or decimal.",
            "Not hex bytes in the fixed bytes: \"0g\". Write two hex digits a byte, such as \"1a"
                + " 80\" or \"0x1a,0x80\".");
  }

  @Test
  void registersOfOneAndTwoBytes() throws Exception {
    assertThat(Addresses.register("")).isEmpty();
    assertThat(Addresses.register("0x80")).containsExactly(0x80);
    assertThat(Addresses.register("128")).containsExactly(0x80);
    assertThat(Addresses.register("0x0080")).containsExactly(0, 0x80);
    assertThat(Addresses.register("258")).containsExactly(1, 2);
  }
}
