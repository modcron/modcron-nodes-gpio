// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import com.modcron.node.NodeError;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The one place that checks a device can be reached before anything opens it: the device file is
 * there, it is a device, and the server's user may read and write it. (Native access is the
 * server's to decide, by its setting; a running JVM cannot tell a plugin whether it was started
 * with the option, so the plugin does not guess, and says so in words if a call is refused: {@link
 * Errno}.) Every refusal says what to change. The kernel has the last word: what passes here can
 * still be refused when the device is opened, and that is said in words too ({@link Errno}).
 */
public final class DeviceAccess {

  private DeviceAccess() {}

  /** This plugin's id, as the server setting names it. */
  public static final String PLUGIN_ID = "modcron-nodes-gpio";

  private static final int S_IFMT = 0170000;
  private static final int S_IFCHR = 0020000;

  /** Refuses in words unless the device can be opened by this server. */
  public static void check(Device device) throws NodeError {
    Path path = Path.of(device.path());
    if (!Files.exists(path)) {
      throw new NodeError(
          "There is no "
              + device.kind()
              + " "
              + path
              + " on this server. Check the device's name (ls /dev on the machine). If Modcron runs"
              + " in a container, pass the device in: in compose.yaml, devices: [\""
              + path
              + ":"
              + path
              + "\"] (the plugin's README, Raspberry Pi).");
    }
    int mode;
    int uid;
    int gid;
    try {
      mode = (Integer) Files.getAttribute(path, "unix:mode");
      uid = (Integer) Files.getAttribute(path, "unix:uid");
      gid = (Integer) Files.getAttribute(path, "unix:gid");
    } catch (IOException | UnsupportedOperationException | IllegalArgumentException e) {
      throw new NodeError(
          "Could not read what "
              + path
              + " is ("
              + e.getMessage()
              + "), so the "
              + device.kind()
              + " cannot be used.",
          e);
    }
    if ((mode & S_IFMT) != S_IFCHR) {
      throw new NodeError(
          path
              + " is not a device file, so it is not a "
              + device.kind()
              + ". Check the device's name.");
    }
    if (!Files.isReadable(path) || !Files.isWritable(path)) {
      Ids me = Ids.ofThisProcess();
      throw new NodeError(
          "This server (user "
              + me.uid
              + ", groups "
              + me.groups
              + ") may not open the "
              + device.kind()
              + " "
              + path
              + ": it belongs to user "
              + uid
              + " and group "
              + gid
              + ", mode "
              + Integer.toOctalString(mode & 0777)
              + ". Give the server's user the device's group: in compose.yaml, group_add: [\""
              + gid
              + "\"] (or the docker run option --group-add "
              + gid
              + "). Never run Modcron privileged for this.");
    }
  }

  /** The user and groups this process runs as, from /proc/self/status (Linux). */
  private record Ids(String uid, String groups) {
    static Ids ofThisProcess() {
      String uid = "?";
      String groups = "none";
      try {
        List<String> lines = Files.readAllLines(Path.of("/proc/self/status"));
        for (String l : lines) {
          if (l.startsWith("Uid:")) {
            String[] f = l.substring(4).trim().split("\\s+");
            if (f.length > 1) uid = f[1];
          } else if (l.startsWith("Groups:")) {
            String g = l.substring(7).trim();
            groups = g.isEmpty() ? "none besides its own" : g.replaceAll("\\s+", ", ");
          }
        }
      } catch (IOException | RuntimeException e) {
        // not Linux, or /proc not mounted: the words say "?"
      }
      return new Ids(uid, groups);
    }
  }
}
