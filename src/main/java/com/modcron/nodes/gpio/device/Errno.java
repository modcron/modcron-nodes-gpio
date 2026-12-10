// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Words for a failed system call. Pi4J's FFM bindings end their exceptions' text with the C
 * library's words and the error number, "...: Device or resource busy (16)"; this finds the number
 * and says what it means for the device, so no node shows a call's raw arguments.
 */
public final class Errno {

  private Errno() {}

  public static final int EPERM = 1;
  public static final int ENOENT = 2;
  public static final int EIO = 5;
  public static final int ENXIO = 6;
  public static final int EACCES = 13;
  public static final int EBUSY = 16;
  public static final int ENODEV = 19;
  public static final int EINVAL = 22;
  public static final int ENOTTY = 25;
  public static final int EOPNOTSUPP = 95;

  private static final Pattern TAIL = Pattern.compile(":\\s*([^:]*?)\\s*\\((\\d{1,4})\\)\\s*$");

  /** The error number at the end of a failure's text (or its causes'), or -1. */
  public static int of(Throwable failure) {
    for (Throwable t = failure; t != null; t = t.getCause()) {
      String m = t.getMessage();
      if (m == null) continue;
      Matcher x = TAIL.matcher(m);
      if (x.find()) return Integer.parseInt(x.group(2));
    }
    return -1;
  }

  /** True when the number says the device is no longer there. */
  public static boolean gone(int errno) {
    return errno == ENODEV || errno == ENXIO || errno == ENOENT || errno == EIO;
  }

  /**
   * What happened, in words: "Could not &lt;doing&gt; &lt;what&gt;: &lt;meaning&gt;."
   *
   * @param doing "open", "set", "read"
   * @param what "line 17 (header pin 11) of /dev/gpiochip0"
   */
  public static String words(Throwable failure, String doing, String what) {
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof DeviceRefused && t.getMessage() != null) return t.getMessage();
      if (t instanceof IllegalCallerException) {
        return "Could not "
            + doing
            + " "
            + what
            + ": this server does not allow the plugin "
            + DeviceAccess.PLUGIN_ID
            + " native access, which it needs to reach the machine's devices. Name "
            + DeviceAccess.PLUGIN_ID
            + " in the server setting modcron.plugins.native-access (in the container image, the"
            + " environment variable MODCRON_PLUGINS_NATIVE_ACCESS) and restart the server.";
      }
    }
    int n = of(failure);
    String meaning =
        switch (n) {
          case EBUSY ->
              "it is in use by another program or by the kernel (a driver, such as one an overlay"
                  + " in config.txt switched on, or another container)";
          case EACCES, EPERM ->
              "this server may not use it (give the server's user the device's group: the plugin's"
                  + " README, Raspberry Pi)";
          case ENODEV, ENXIO, ENOENT ->
              "the device is no longer there (unplugged, or its driver unloaded)";
          case EIO -> "the device reported an input/output error (it may have been unplugged)";
          case EINVAL ->
              "the device refused the request: it may not have this line, or not support this"
                  + " setting";
          case ENOTTY, EOPNOTSUPP ->
              "the device does not support this (is it the right kind of device?)";
          default -> {
            String said = said(failure);
            yield said == null ? describe(failure) : said;
          }
        };
    if (meaning.endsWith(".")) meaning = meaning.substring(0, meaning.length() - 1);
    return "Could not " + doing + " " + what + ": " + meaning + ".";
  }

  private static String said(Throwable failure) {
    for (Throwable t = failure; t != null; t = t.getCause()) {
      String m = t.getMessage();
      if (m == null) continue;
      Matcher x = TAIL.matcher(m);
      if (x.find()) return x.group(1) + " (error " + x.group(2) + ")";
    }
    return null;
  }

  private static String describe(Throwable failure) {
    Throwable deepest = failure;
    while (deepest.getCause() != null && deepest.getCause() != deepest)
      deepest = deepest.getCause();
    String m = deepest.getMessage();
    if (m != null && !m.isBlank() && m.length() < 300) return m;
    return "it failed (" + deepest.getClass().getSimpleName() + ")";
  }
}
