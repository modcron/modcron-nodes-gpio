// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.i2c;

import com.pi4j.context.Context;
import com.pi4j.exception.Pi4JException;
import com.pi4j.exception.ShutdownException;
import com.pi4j.io.i2c.I2C;
import com.pi4j.io.i2c.I2CBase;
import com.pi4j.io.i2c.I2CBusBase;
import com.pi4j.io.i2c.I2CConfig;
import com.pi4j.io.i2c.I2CProvider;
import com.pi4j.io.i2c.I2CProviderBase;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.Callable;

/**
 * Pi4J's I2C devices on the I2C bus device ({@code /dev/i2c-N}), the plugin's own, on Pi4J's FFM
 * bindings ({@link BusTransfers}). Every read with a register is one write-then-read transfer.
 * Pi4J's own FFM provider is not used: it refuses by group names a container does not have.
 */
final class BusDevices extends I2CProviderBase {

  static final String ID = "modcron-i2c";

  BusDevices() {
    super(ID, "Modcron I2C");
  }

  @Override
  public I2C create(I2CConfig config) {
    // the bus is opened here, before the registry reserves the address: a bus that cannot be
    // opened leaves nothing reserved, so the next try in the same context is not refused
    BusDevice device = new BusDevice(this, config);
    try {
      context.registry().add(device);
    } catch (RuntimeException e) {
      device.close();
      throw e;
    }
    return device;
  }

  /** The bus a device is on: Pi4J asks for one; the plugin takes turns itself ({@code Turns}). */
  static final class Bus extends I2CBusBase {
    Bus(I2CConfig config) {
      super(config);
    }

    @Override
    public <R> R execute(I2C i2c, Callable<R> action) {
      return _execute(i2c, action);
    }
  }

  /** One device address on a bus, with a descriptor of the bus of its own. */
  static final class BusDevice extends I2CBase<Bus> {

    private final String path;
    private final int address;
    private volatile int fd;

    BusDevice(I2CProvider provider, I2CConfig config) {
      super(provider, config, new Bus(config));
      this.path = "/dev/i2c-" + config.bus();
      this.address = config.device();
      this.fd = BusTransfers.open(path);
    }

    private int fd() {
      int f = fd;
      if (f <= 0) throw new Pi4JException(path + " is closed");
      return f;
    }

    private byte[] transfer(byte[] write, int readLength) {
      return BusTransfers.transfer(fd(), path, address, write, readLength);
    }

    @Override
    public void writeThenRead(
        byte[] write,
        int writeOffset,
        int writeSize,
        int readDelayNanos,
        byte[] read,
        int readOffset,
        int readSize) {
      Objects.checkFromIndexSize(writeOffset, writeSize, write.length);
      Objects.checkFromIndexSize(readOffset, readSize, read.length);
      byte[] got =
          transfer(Arrays.copyOfRange(write, writeOffset, writeOffset + writeSize), readSize);
      System.arraycopy(got, 0, read, readOffset, readSize);
    }

    @Override
    public int read() {
      return transfer(null, 1)[0] & 0xff;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
      Objects.checkFromIndexSize(offset, length, buffer.length);
      System.arraycopy(transfer(null, length), 0, buffer, offset, length);
      return length;
    }

    @Override
    public int write(byte b) {
      transfer(new byte[] {b}, 0);
      return 1;
    }

    @Override
    public int write(byte[] data, int offset, int length) {
      Objects.checkFromIndexSize(offset, length, data.length);
      transfer(Arrays.copyOfRange(data, offset, offset + length), 0);
      return length;
    }

    @Override
    public int readRegister(int register) {
      return transfer(new byte[] {(byte) register}, 1)[0] & 0xff;
    }

    @Override
    public int readRegister(byte[] register, byte[] buffer, int offset, int length) {
      Objects.checkFromIndexSize(offset, length, buffer.length);
      System.arraycopy(transfer(register, length), 0, buffer, offset, length);
      return length;
    }

    @Override
    public int readRegister(int register, byte[] buffer, int offset, int length) {
      return readRegister(new byte[] {(byte) register}, buffer, offset, length);
    }

    @Override
    public int writeRegister(int register, byte b) {
      transfer(new byte[] {(byte) register, b}, 0);
      return 1;
    }

    @Override
    public int writeRegister(int register, byte[] data, int offset, int length) {
      return writeRegister(new byte[] {(byte) register}, data, offset, length);
    }

    @Override
    public int writeRegister(byte[] register, byte[] data, int offset, int length) {
      Objects.checkFromIndexSize(offset, length, data.length);
      byte[] all = new byte[register.length + length];
      System.arraycopy(register, 0, all, 0, register.length);
      System.arraycopy(data, offset, all, register.length, length);
      transfer(all, 0);
      return length;
    }

    @Override
    public void close() {
      super.close();
      int f = fd;
      fd = -1;
      BusTransfers.close(f);
    }

    @Override
    public I2C shutdownInternal(Context context) throws ShutdownException {
      try {
        return super.shutdownInternal(context);
      } finally {
        close();
      }
    }
  }
}
