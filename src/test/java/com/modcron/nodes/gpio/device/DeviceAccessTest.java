// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

import com.pi4j.exception.Pi4JException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The one "present and permitted" check, and the words for what the kernel says. */
class DeviceAccessTest {

  static Device device(String path) {
    return new Device(path, "GPIO chip", List::of);
  }

  @Test
  void aRefusedNativeCallIsSaidInWordsNamingTheSetting() {
    var refused =
        new IllegalStateException(
            "x", new IllegalCallerException("Illegal native access from an unnamed module"));
    assertThat(Errno.words(refused, "open", "line 4 of /dev/gpiochip0"))
        .isEqualTo(
            "Could not open line 4 of /dev/gpiochip0: this server has not allowed GPIO to reach the machine's"
                + " devices yet (add modcron-nodes-gpio to the setting modcron.plugins.native-access, then"
                + " restart the server).");
  }

  @Test
  void anErrorWithNoWordsIsNeverSaidAsAJavaClassName() {
    assertThat(Errno.words(new RuntimeException(), "read", "line 4 of /dev/gpiochip0"))
        .isEqualTo("Could not read line 4 of /dev/gpiochip0: it failed and the system gave no reason.")
        .doesNotContain("Exception");
  }

  @Test
  void aMissingDeviceSaysHowToPassItIn() {
    assertThatThrownBy(() -> DeviceAccess.check(device("/dev/gpiochip9")))
        .hasMessageContaining("There is no GPIO chip /dev/gpiochip9 on this server")
        .hasMessageContaining("devices: [\"/dev/gpiochip9:/dev/gpiochip9\"]");
  }

  @Test
  void aFileThatIsNoDeviceIsRefused(@TempDir Path dir) throws Exception {
    Path f = Files.writeString(dir.resolve("gpiochip0"), "");
    assertThatThrownBy(() -> DeviceAccess.check(device(f.toString())))
        .hasMessageContaining("is not a device file, so it is not a GPIO chip");
  }

  @Test
  void aDeviceThisServerMayUsePasses() {
    assertThatCode(() -> DeviceAccess.check(device("/dev/null"))).doesNotThrowAnyException();
  }

  @Test
  void aDeviceThisServerMayNotOpenNamesItsGroupAndTheFix() throws Exception {
    Path locked;
    try (Stream<Path> all = Files.list(Path.of("/dev"))) {
      locked =
          all.filter(p -> !Files.isSymbolicLink(p))
              .filter(p -> !Files.isDirectory(p))
              .filter(p -> !Files.isReadable(p) || !Files.isWritable(p))
              .findFirst()
              .orElse(null);
    }
    assumeThat(locked).as("a device this user may not open").isNotNull();
    int gid = (Integer) Files.getAttribute(locked, "unix:gid");
    assertThatThrownBy(() -> DeviceAccess.check(device(locked.toString())))
        .hasMessageContaining("may not open the GPIO chip " + locked)
        .hasMessageContaining("group_add: [\"" + gid + "\"]")
        .hasMessageContaining("Never run Modcron privileged");
  }

  @Test
  void errnoWordsNeverShowTheCallsArguments() {
    var busy =
        new Pi4JException(
            "Error during call to method 'call' with data '[5, 3224417287, LineRequest[...]]':"
                + " Device or resource busy (16)");
    assertThat(Errno.of(busy)).isEqualTo(16);
    assertThat(Errno.words(busy, "open", "line 17 of /dev/gpiochip0"))
        .startsWith("Could not open line 17 of /dev/gpiochip0: it is in use by another program")
        .doesNotContain("LineRequest");
    var wrapped =
        new IllegalStateException(
            "Failed to initialize IO x", new Pi4JException("x: No such device (19)"));
    assertThat(Errno.words(wrapped, "read", "line 4")).contains("no longer there");
    assertThat(Errno.gone(Errno.of(wrapped))).isTrue();
    var odd = new Pi4JException("x: Stale file handle (116)");
    assertThat(Errno.words(odd, "read", "line 4"))
        .isEqualTo("Could not read line 4: Stale file handle (error 116).");
    var refused =
        new IllegalStateException(
            "wrapped", new DeviceRefused("Line 4 is in use by 'x'. Only one may use a line."));
    assertThat(Errno.words(refused, "open", "line 4"))
        .isEqualTo("Line 4 is in use by 'x'. Only one may use a line.");
  }
}
