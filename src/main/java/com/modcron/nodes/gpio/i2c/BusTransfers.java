// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.i2c;

import com.modcron.nodes.gpio.device.DeviceRefused;
import com.modcron.nodes.gpio.device.Errno;
import com.pi4j.exception.Pi4JException;
import com.pi4j.plugin.ffm.common.Pi4JLayout;
import com.pi4j.plugin.ffm.common.file.FileDescriptorNative;
import com.pi4j.plugin.ffm.common.file.FileFlag;
import com.pi4j.plugin.ffm.common.i2c.I2cConstants;
import com.pi4j.plugin.ffm.common.i2c.rdwr.I2CMessage;
import com.pi4j.plugin.ffm.common.i2c.rdwr.RDWRData;
import com.pi4j.plugin.ffm.common.ioctl.Command;
import com.pi4j.plugin.ffm.common.ioctl.IoctlNative;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Transfers on an I2C bus device ({@code /dev/i2c-N}) with Pi4J's FFM bindings: one {@code
 * I2C_RDWR} call per transfer, so a write followed by a read is one transfer on the wire (a
 * repeated start, no stop between them) and no other program's transfer can come between.
 */
final class BusTransfers {

  private BusTransfers() {}

  /** The kernel's answer when a device did not acknowledge its address (Linux EREMOTEIO). */
  static final int EREMOTEIO = 121;

  static final int ETIMEDOUT = 110;
  static final int EAGAIN = 11;

  private static final IoctlNative IOCTL = new IoctlNative();
  private static final FileDescriptorNative FILES = new FileDescriptorNative();

  /** Opens the bus and checks it can make plain I2C transfers. Returns its descriptor. */
  static int open(String device) {
    int fd = FILES.open(device, FileFlag.O_RDWR | FileFlag.O_CLOEXEC);
    try {
      // through the struct form of the call: Pi4J 4.0.2's call(fd, command, long) has a native
      // handle returning long cast to int, which fails on every machine ("cannot convert")
      long funcs = IOCTL.call(fd, Command.getI2CFuncs(), new Funcs(0)).value();
      if ((funcs & I2cConstants.I2C_FUNC_I2C.getValue()) == 0) {
        throw new DeviceRefused(
            device
                + " cannot make plain I2C transfers (it is an SMBus-only adapter), which the I2C"
                + " nodes need.");
      }
      return fd;
    } catch (RuntimeException e) {
      close(fd);
      throw e;
    }
  }

  /**
   * One transfer: writes {@code write} (if any) to the device, then reads {@code readLength} bytes
   * (if any) from it.
   */
  static byte[] transfer(int fd, String device, int address, byte[] write, int readLength) {
    boolean writes = write != null && write.length > 0;
    boolean reads = readLength > 0;
    if (!writes && !reads) return new byte[0];
    I2CMessage[] msgs = new I2CMessage[(writes ? 1 : 0) + (reads ? 1 : 0)];
    int i = 0;
    if (writes) msgs[i++] = new I2CMessage(address, 0, write.length, write.clone());
    if (reads) {
      msgs[i] =
          new I2CMessage(
              address, I2cConstants.I2C_M_RD.getValue(), readLength, new byte[readLength]);
    }
    try {
      RDWRData done =
          IOCTL.call(fd, I2cConstants.I2C_RDWR.getValue(), new RDWRData(msgs, msgs.length));
      return reads ? done.msgs()[msgs.length - 1].buf() : new byte[0];
    } catch (Pi4JException e) {
      throw refused(e, device, address);
    }
  }

  /** The adapter's functions, an unsigned long the kernel writes (I2C_FUNCS). */
  record Funcs(long value) implements Pi4JLayout {
    static final MemoryLayout LAYOUT = ValueLayout.JAVA_LONG;

    @Override
    public MemoryLayout getMemoryLayout() {
      return LAYOUT;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Funcs from(MemorySegment buffer) {
      return new Funcs(buffer.get(ValueLayout.JAVA_LONG, 0));
    }

    @Override
    public void to(MemorySegment buffer) {
      buffer.set(ValueLayout.JAVA_LONG, 0, value);
    }
  }

  static void close(int fd) {
    if (fd > 0) {
      try {
        FILES.close(fd);
      } catch (RuntimeException ignored) {
        // a bus whose adapter has gone: the kernel lets go of the descriptor all the same
      }
    }
  }

  /** The failures of a transfer that mean something particular on I2C, said in words. */
  private static RuntimeException refused(Pi4JException e, String device, int address) {
    int n = Errno.of(e);
    String at = Addresses.show(address) + " on " + device;
    return switch (n) {
      case EREMOTEIO, Errno.ENXIO ->
          new DeviceRefused(
              "No device answered at "
                  + at
                  + ". Check the address, the wiring and the device's power (i2cdetect -y "
                  + busNumber(device)
                  + " on the machine lists the addresses that answer).");
      case ETIMEDOUT, EAGAIN ->
          new DeviceRefused(
              "The transfer with "
                  + at
                  + " timed out: the bus may be held low (a device stuck mid-transfer, or a"
                  + " wiring fault) or the device is too slow for the bus's speed.");
      default -> e;
    };
  }

  private static String busNumber(String device) {
    int dash = device.lastIndexOf('-');
    return dash < 0 ? "1" : device.substring(dash + 1);
  }
}
