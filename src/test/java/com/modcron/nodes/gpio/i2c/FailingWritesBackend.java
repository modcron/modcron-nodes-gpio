// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.i2c;

import com.modcron.node.NodeError;
import com.modcron.nodes.gpio.device.Backend;
import com.modcron.nodes.gpio.device.Device;
import com.modcron.nodes.gpio.device.MockBackend;
import com.pi4j.Pi4J;
import com.pi4j.context.Context;
import com.pi4j.exception.Pi4JException;
import com.pi4j.io.i2c.I2C;
import com.pi4j.io.i2c.I2CConfig;
import com.pi4j.plugin.mock.provider.i2c.MockI2C;
import com.pi4j.plugin.mock.provider.i2c.MockI2CProviderImpl;

/**
 * A test backend whose I2C devices fail every write as the kernel does when a transfer breaks off
 * part-way (Linux EREMOTEIO): the bytes may have gone out.
 */
public final class FailingWritesBackend implements Backend {

  @Override
  public Context open(Device device) throws NodeError {
    Context c =
        Pi4J.newContextBuilder()
            .noAutoDetect()
            .noAutoInject()
            .disableShutdownHook()
            .add(new Provider())
            .build();
    MockBackend.OPENED.add(c);
    return c;
  }

  static final class Provider extends MockI2CProviderImpl {
    @Override
    public I2C create(I2CConfig config) {
      I2C i2c = new Failing(this, config);
      context.registry().add(i2c);
      return i2c;
    }
  }

  static final class Failing extends MockI2C {
    Failing(Provider provider, I2CConfig config) {
      super(provider, config);
    }

    @Override
    public int write(byte[] data, int offset, int length) {
      throw new Pi4JException("Error during call to method 'call': Remote I/O error (121)");
    }

    @Override
    public int writeRegister(int register, byte[] data, int offset, int length) {
      throw new Pi4JException("Error during call to method 'call': Remote I/O error (121)");
    }
  }
}
