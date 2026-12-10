// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.spi;

import com.modcron.nodes.gpio.device.DeviceRefused;
import com.pi4j.context.Context;
import com.pi4j.exception.Pi4JException;
import com.pi4j.exception.ShutdownException;
import com.pi4j.io.spi.Spi;
import com.pi4j.io.spi.SpiBase;
import com.pi4j.io.spi.SpiConfig;
import com.pi4j.io.spi.SpiProvider;
import com.pi4j.io.spi.SpiProviderBase;
import com.pi4j.plugin.ffm.common.file.FileDescriptorNative;
import com.pi4j.plugin.ffm.common.file.FileFlag;
import com.pi4j.plugin.ffm.common.ioctl.Command;
import com.pi4j.plugin.ffm.common.ioctl.IoctlNative;
import com.pi4j.plugin.ffm.common.spi.SpiTransferBuffer;
import java.util.Arrays;
import java.util.Objects;

/**
 * Pi4J's SPI devices on the Linux SPI device ({@code /dev/spidevB.C}), the plugin's own, on Pi4J's
 * FFM bindings. Every transfer is one {@code SPI_IOC_MESSAGE} call, full duplex: as many bytes come
 * in as go out. The mode is set again before each transfer, since the kernel keeps one mode per SPI
 * device for every program using it. Pi4J's own FFM provider is not used: it refuses by group names
 * a container does not have.
 */
final class Spidevs extends SpiProviderBase {

  static final String ID = "modcron-spi";

  private static final IoctlNative IOCTL = new IoctlNative();
  private static final FileDescriptorNative FILES = new FileDescriptorNative();

  Spidevs() {
    super(ID, "Modcron SPI");
  }

  @Override
  public Spi create(SpiConfig config) {
    // the device is opened here, before the registry reserves the address: one that cannot be
    // opened leaves nothing reserved, so the next try in the same context is not refused
    Spidev spi = new Spidev(this, config);
    try {
      context.registry().add(spi);
    } catch (RuntimeException e) {
      spi.close();
      throw e;
    }
    return spi;
  }

  /** One SPI device, with a descriptor of its own. */
  static final class Spidev extends SpiBase {

    private final String path;
    private final int mode;
    private final int speed;
    private volatile int fd;

    Spidev(SpiProvider provider, SpiConfig config) {
      super(provider, config);
      this.path = "/dev/spidev" + config.bus().getBus() + "." + config.channel();
      this.mode = config.mode().getMode();
      this.speed = config.baud();
      int f = FILES.open(path, FileFlag.O_RDWR | FileFlag.O_CLOEXEC);
      try {
        IOCTL.call(f, Command.getSpiIocWrBitsPerWord(), 8);
        IOCTL.call(f, Command.getSpiIocWrMaxSpeedHz(), speed);
      } catch (RuntimeException e) {
        Spidevs.close(f);
        throw e;
      }
      this.fd = f;
      this.isOpen = true;
    }

    @Override
    public int transfer(byte[] write, int writeOffset, byte[] read, int readOffset, int n) {
      Objects.checkFromIndexSize(writeOffset, n, write.length);
      Objects.checkFromIndexSize(readOffset, n, read.length);
      int f = fd;
      if (f <= 0) throw new Pi4JException(path + " is closed");
      if (n == 0) return 0;
      IOCTL.call(f, Command.getSpiIocWrMode(), mode);
      SpiTransferBuffer done =
          IOCTL.call(
              f,
              Command.getSpiIocMessage(1),
              new SpiTransferBuffer(
                  Arrays.copyOfRange(write, writeOffset, writeOffset + n),
                  new byte[n],
                  n,
                  speed,
                  0,
                  (byte) 8,
                  (byte) 0,
                  (byte) 0,
                  (byte) 0,
                  (byte) 0,
                  (byte) 0));
      byte[] in = done.getRxBuffer();
      if (in == null || in.length < n) {
        throw new DeviceRefused(path + " gave back fewer bytes than it was sent.");
      }
      System.arraycopy(in, 0, read, readOffset, n);
      return n;
    }

    @Override
    public int write(byte b) {
      return write(new byte[] {b}, 0, 1);
    }

    @Override
    public int write(byte[] data, int offset, int length) {
      return transfer(data, offset, new byte[length], 0, length);
    }

    @Override
    public int read() {
      byte[] b = new byte[1];
      transfer(new byte[1], 0, b, 0, 1);
      return b[0] & 0xff;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
      return transfer(new byte[length], 0, buffer, offset, length);
    }

    @Override
    public void close() {
      super.close();
      int f = fd;
      fd = -1;
      Spidevs.close(f);
    }

    @Override
    public Spi shutdownInternal(Context context) throws ShutdownException {
      try {
        return super.shutdownInternal(context);
      } finally {
        close();
      }
    }
  }

  private static void close(int fd) {
    if (fd > 0) {
      try {
        FILES.close(fd);
      } catch (RuntimeException ignored) {
        // a device that has gone: the kernel lets go of the descriptor all the same
      }
    }
  }
}
