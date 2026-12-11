// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.nodes.gpio.device.Backend;
import com.modcron.nodes.gpio.device.MockBackend;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The smallest server Modcron is made for (a 128 MB heap): two Shift Out nodes at once, each sent
 * frames at its limit (4096 bytes, one as an array of numbers and one as hex text) as fast as they
 * are taken, with every tenth one over the limit. Every Modcron message is handled or refused in
 * words, and the server never exits.
 */
class ShiftOutLimitTest {

  @Test
  void twoShiftOutsAtTheirLimitAtTheSmallestHeap() throws Exception {
    // the image's own JVM arguments at 128 MB (Serial collector below 256 MB)
    java.util.List<String> cmd = new java.util.ArrayList<>();
    cmd.add(java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString());
    cmd.addAll(
        java.util.List.of(
            "-Xmx128m",
            "-XX:+UseSerialGC",
            "-XX:TrimNativeHeapInterval=5000",
            "-XX:+ExitOnOutOfMemoryError",
            "--enable-native-access=ALL-UNNAMED",
            "-cp",
            System.getProperty("java.class.path"),
            TwoAtTheLimit.class.getName()));
    Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
    String output = new String(p.getInputStream().readAllBytes());
    assertThat(p.waitFor(300, java.util.concurrent.TimeUnit.SECONDS)).as(output).isTrue();
    assertThat(p.exitValue()).as("a result or words, never an exit: " + output).isZero();
    assertThat(output).doesNotContain("OutOfMemoryError");
    assertThat(output).contains("array handled 90, refused in words 10");
    assertThat(output).contains("hex handled 90, refused in words 10");
    output
        .lines()
        .filter(l -> l.contains(" handled "))
        .forEach(l -> System.out.println("ShiftOutLimitTest: " + l));
  }

  /** Run in a JVM of its own at -Xmx128m by the test above. */
  public static final class TwoAtTheLimit {

    static final int MESSAGES = 100;
    static final int BYTES = ShiftOut.MAX_BYTES;

    public static void main(String[] args) throws Exception {
      com.modcron.testing.ServerJvm.requireImageCollector();
      System.setProperty(Backend.TEST_BACKEND, MockBackend.class.getName());
      MockBackend.recording = false; // a frame is 65,000 calls: the fake keeps none of them
      StringBuilder array = new StringBuilder("[");
      for (int i = 0; i < BYTES; i++) array.append(i == 0 ? "" : ",").append(i & 0xff);
      String numbers = array.append("]").toString();
      String hex = "a5".repeat(BYTES);
      AtomicInteger failed = new AtomicInteger();
      try (NodeHarness a =
              NodeHarness.of(ShiftOut.class)
                  .smallestServer()
                  .service("pi", new GpioChip("/dev/gpiochip0"))
                  .config(Map.of("chip", "pi", "dataLine", 23, "clockLine", 24, "bitRate", 1_000_000))
                  .start();
          NodeHarness b =
              NodeHarness.of(ShiftOut.class)
                  .smallestServer()
                  .service("pi", new GpioChip("/dev/gpiochip0"))
                  .config(Map.of("chip", "pi", "dataLine", 5, "clockLine", 6, "bitRate", 1_000_000))
                  .start()) {
        Thread ta = Thread.ofPlatform().start(() -> feed("array", a, numbers, failed));
        Thread tb = Thread.ofPlatform().start(() -> feed("hex", b, "\"" + hex + "\"", failed));
        ta.join();
        tb.join();
      }
      System.exit(failed.get() == 0 ? 0 : 1);
    }

    static void feed(String name, NodeHarness h, String frame, AtomicInteger failed) {
      int handled = 0;
      int refused = 0;
      for (int i = 1; i <= MESSAGES; i++) {
        boolean tooMuch = i % 10 == 0;
        String body = frame;
        if (tooMuch) {
          body = frame.startsWith("[") ? frame.replace("]", ",1]") : "\"" + "00".repeat(BYTES + 1) + "\"";
        }
        h.send(body);
        Message out = h.poll("out", Duration.ofSeconds(20));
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
