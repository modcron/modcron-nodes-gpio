// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.pi4j.context.Context;
import com.pi4j.exception.InitializeException;
import com.pi4j.exception.Pi4JException;
import com.pi4j.exception.ShutdownException;
import com.pi4j.io.exception.IOException;
import com.pi4j.io.gpio.digital.DigitalOutput;
import com.pi4j.io.gpio.digital.DigitalOutputBase;
import com.pi4j.io.gpio.digital.DigitalOutputConfig;
import com.pi4j.io.gpio.digital.DigitalOutputProvider;
import com.pi4j.io.gpio.digital.DigitalOutputProviderBase;
import com.pi4j.io.gpio.digital.DigitalState;

/**
 * Pi4J's digital outputs on the GPIO character device, the plugin's own. The line is requested
 * already at its initial level (Pi4J's own provider requests it low and then sets it, a glitch on a
 * line meant to start high). Its level is read back from the kernel.
 */
final class LineOutputs extends DigitalOutputProviderBase {

  static final String ID = "modcron-gpio-output";

  LineOutputs() {
    super(ID, "Modcron GPIO output");
  }

  @Override
  public DigitalOutput create(DigitalOutputConfig config) {
    LineOutput output = new LineOutput(this, config);
    context.registry().add(output);
    return output;
  }

  /** One output line. */
  static final class LineOutput extends DigitalOutputBase {

    private final String device;
    private final int line;
    private volatile int fd = -1;

    LineOutput(DigitalOutputProvider provider, DigitalOutputConfig config) {
      super(provider, config);
      this.device = "/dev/gpiochip" + config.bus();
      this.line = config.bcm();
    }

    @Override
    public DigitalOutput initialize(Context context) throws InitializeException {
      try {
        fd = LineRequests.output(device, line, config().initialState() == DigitalState.HIGH);
      } catch (RuntimeException e) {
        throw new InitializeException(e); // so Pi4J takes the line out of its registry again
      }
      return super.initialize(context); // sets the initial state again: no change on the line
    }

    @Override
    public DigitalOutput state(DigitalState state) throws IOException {
      if (fd < 0) throw new Pi4JException("Line " + line + " of " + device + " is closed");
      LineRequests.write(fd, state == DigitalState.HIGH);
      return super.state(state);
    }

    @Override
    public DigitalState state() {
      if (fd < 0) throw new Pi4JException("Line " + line + " of " + device + " is closed");
      return LineRequests.read(fd) ? DigitalState.HIGH : DigitalState.LOW;
    }

    @Override
    public DigitalOutput shutdownInternal(Context context) throws ShutdownException {
      try {
        super.shutdownInternal(context); // the level at stop, if one is set
      } finally {
        int f = fd;
        fd = -1;
        LineRequests.close(f);
      }
      return this;
    }
  }
}
