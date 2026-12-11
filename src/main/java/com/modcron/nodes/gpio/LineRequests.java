// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.modcron.nodes.gpio.device.DeviceRefused;
import com.pi4j.exception.Pi4JException;
import com.pi4j.plugin.ffm.common.file.FileDescriptorNative;
import com.pi4j.plugin.ffm.common.file.FileFlag;
import com.pi4j.plugin.ffm.common.gpio.PinFlag;
import com.pi4j.plugin.ffm.common.gpio.enums.LineAttributeId;
import com.pi4j.plugin.ffm.common.gpio.structs.ChipInfo;
import com.pi4j.plugin.ffm.common.gpio.structs.LineAttribute;
import com.pi4j.plugin.ffm.common.gpio.structs.LineConfig;
import com.pi4j.plugin.ffm.common.gpio.structs.LineConfigAttribute;
import com.pi4j.plugin.ffm.common.gpio.structs.LineInfo;
import com.pi4j.plugin.ffm.common.gpio.structs.LineRequest;
import com.pi4j.plugin.ffm.common.gpio.structs.LineValues;
import com.pi4j.plugin.ffm.common.ioctl.Command;
import com.pi4j.plugin.ffm.common.ioctl.IoctlNative;
import java.nio.charset.StandardCharsets;

/**
 * Requests one line of a GPIO chip from the kernel, through the GPIO character device's version 2
 * interface, with Pi4J's FFM bindings. A line request is a file descriptor of its own: the line is
 * held until it is closed, and the kernel refuses it (busy) to anyone else meanwhile.
 *
 * <p>Before asking, the chip's own description is read, so a line the chip does not have, or one
 * another program holds, is refused naming the chip's size or the holder.
 */
final class LineRequests {

  private LineRequests() {}

  /** The name the kernel shows for our lines (gpioinfo's "consumer"). */
  static final String CONSUMER = "modcron";

  /** How many edges the kernel keeps for a line while the watcher is busy: the most it allows. */
  static final int KERNEL_EVENT_BUFFER = 1024;

  private static final IoctlNative IOCTL = new IoctlNative();
  private static final FileDescriptorNative FILES = new FileDescriptorNative();

  /** An input line, reporting both edges, with its bias. Returns the line request's descriptor. */
  static int input(String device, int line, long biasFlag) {
    long flags =
        PinFlag.INPUT.getValue()
            | PinFlag.EDGE_RISING.getValue()
            | PinFlag.EDGE_FALLING.getValue()
            | biasFlag;
    return request(
        device,
        new int[] {line},
        new LineConfig(flags, 0, new LineConfigAttribute[0]),
        KERNEL_EVENT_BUFFER);
  }

  /** An output line, driven at the given level from the moment it is requested (no glitch). */
  static int output(String device, int line, boolean high) {
    long flags = PinFlag.OUTPUT.getValue();
    LineConfigAttribute[] attrs =
        high
            ? new LineConfigAttribute[] {
              new LineConfigAttribute(
                  new LineAttribute(
                      LineAttributeId.GPIO_V2_LINE_ATTR_ID_OUTPUT_VALUES.getValue(), 0, 1, 0),
                  1)
            }
            : new LineConfigAttribute[0];
    return request(device, new int[] {line}, new LineConfig(flags, attrs.length, attrs), 0);
  }

  /**
   * Several output lines in ONE line request, each driven at its level in {@code initial} (bit i
   * for line i) from the moment it is requested, so they can change together in one call ({@link
   * #write(int, long, long)}). At most 64 lines.
   */
  static int outputs(String device, int[] lines, long initial) {
    long all = lines.length >= 64 ? -1L : (1L << lines.length) - 1;
    long values = initial & all;
    LineConfigAttribute[] attrs =
        values != 0
            ? new LineConfigAttribute[] {
              new LineConfigAttribute(
                  new LineAttribute(
                      LineAttributeId.GPIO_V2_LINE_ATTR_ID_OUTPUT_VALUES.getValue(),
                      0,
                      values,
                      0),
                  all)
            }
            : new LineConfigAttribute[0];
    return request(
        device, lines, new LineConfig(PinFlag.OUTPUT.getValue(), attrs.length, attrs), 0);
  }

  /** The line's level, read from the kernel. */
  static boolean read(int lineFd) {
    LineValues v = IOCTL.call(lineFd, Command.getGpioV2GetValuesIoctl(), new LineValues(0, 1));
    return (v.bits() & 1) != 0;
  }

  /** Drives an output line. */
  static void write(int lineFd, boolean high) {
    write(lineFd, high ? 1 : 0, 1);
  }

  /**
   * Drives several lines of one request in one call: the lines whose bit is set in {@code mask} take
   * the level of the same bit in {@code values}; the others are left as they are.
   */
  static void write(int lineFd, long values, long mask) {
    IOCTL.call(lineFd, Command.getGpioV2SetValuesIoctl(), new LineValues(values & mask, mask));
  }

  static void close(int fd) {
    if (fd > 0) {
      try {
        FILES.close(fd);
      } catch (RuntimeException ignored) {
        // closing a descriptor of a device that has gone: the kernel lets go of it all the same
      }
    }
  }

  private static int request(String device, int[] lines, LineConfig config, int eventBuffer) {
    int chipFd = FILES.open(device, FileFlag.O_RDWR | FileFlag.O_CLOEXEC);
    try {
      ChipInfo chip = IOCTL.call(chipFd, Command.getGpioGetChipInfoIoctl(), ChipInfo.createEmpty());
      for (int line : lines) {
        if (line >= chip.lines()) {
          throw new LineRefused(
              device
                  + " has "
                  + chip.lines()
                  + " lines (0 to "
                  + (chip.lines() - 1)
                  + "), so it has no line "
                  + line
                  + ".");
        }
      }
      for (int line : lines) {
        LineInfo info =
            IOCTL.call(
                chipFd,
                Command.getGpioV2GetLineInfoIoctl(),
                new LineInfo(new byte[0], new byte[0], line, 0, 0, new LineAttribute[0]));
        if ((info.flags() & PinFlag.USED.getValue()) != 0) {
          throw new LineRefused(inUse(Header.describe(line), device, text(info.consumer())));
        }
      }
      LineRequest asked =
          new LineRequest(
              lines,
              CONSUMER.getBytes(StandardCharsets.US_ASCII),
              config,
              lines.length,
              eventBuffer,
              0);
      LineRequest got = IOCTL.call(chipFd, Command.getGpioV2GetLineIoctl(), asked);
      if (got.fd() <= 0) throw new Pi4JException("The kernel gave no line descriptor");
      return got.fd();
    } finally {
      close(chipFd);
    }
  }

  /** The words for a line another program or the kernel holds. */
  static String inUse(String line, String device, String holder) {
    return line
        + " of "
        + device
        + " is in use by "
        + (holder.isEmpty() || holder.equals("kernel")
            ? "the kernel (gpioinfo shows consumer \"kernel\")"
            : "'" + holder + "'")
        + (holder.equals(CONSUMER)
            ? " (another Modcron server, or a node of this one that has not let go yet)"
            : "")
        + (holder.isEmpty() || holder.equals("kernel")
            ? ": a driver holds it, such as the I2C bus (lines 2 and 3 on a Raspberry Pi"
                + " when I2C is on), SPI or the serial port, switched on in config.txt"
            : "")
        + ". Only one may use a line.";
  }

  private static String text(byte[] cString) {
    int n = 0;
    while (n < cString.length && cString[n] != 0) n++;
    return new String(cString, 0, n, StandardCharsets.UTF_8).strip();
  }

  /** A line the kernel would refuse, said before asking. */
  static final class LineRefused extends DeviceRefused {
    LineRefused(String words) {
      super(words);
    }
  }
}
