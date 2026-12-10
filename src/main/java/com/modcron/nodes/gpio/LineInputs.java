// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import com.pi4j.context.Context;
import com.pi4j.exception.InitializeException;
import com.pi4j.exception.Pi4JException;
import com.pi4j.exception.ShutdownException;
import com.pi4j.io.gpio.digital.DigitalInput;
import com.pi4j.io.gpio.digital.DigitalInputBase;
import com.pi4j.io.gpio.digital.DigitalInputConfig;
import com.pi4j.io.gpio.digital.DigitalInputProvider;
import com.pi4j.io.gpio.digital.DigitalInputProviderBase;
import com.pi4j.io.gpio.digital.DigitalState;
import com.pi4j.io.gpio.digital.DigitalStateChangeEvent;
import com.pi4j.plugin.ffm.common.file.FileDescriptorNative;
import com.pi4j.plugin.ffm.common.gpio.PinFlag;
import com.pi4j.plugin.ffm.common.poll.PollFlag;
import com.pi4j.plugin.ffm.common.poll.PollNative;
import com.pi4j.plugin.ffm.common.poll.structs.PollingData;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Pi4J's digital inputs on the GPIO character device, the plugin's own (Pi4J's FFM provider refuses
 * by group names a container does not have). Each input holds a line request and a watcher thread
 * that waits for the kernel's edge events and hands them on; when the device goes away the watcher
 * ends and {@link LineInput#state()} says so, in the kernel's words.
 */
final class LineInputs extends DigitalInputProviderBase {

  static final String ID = "modcron-gpio-input";

  LineInputs() {
    super(ID, "Modcron GPIO input");
  }

  @Override
  public DigitalInput create(DigitalInputConfig config) {
    LineInput input = new LineInput(this, config);
    context.registry().add(input);
    return input;
  }

  /** One input line. */
  static final class LineInput extends DigitalInputBase {

    /** How long the watcher's wait for an event lasts before it looks whether it should stop. */
    private static final int POLL_MS = 100;

    /**
     * The size of one gpio_v2_line_event: u64 timestamp, u32 id, offset, seqno, line_seqno, 6 u32
     * padding.
     */
    private static final int EVENT_BYTES = 48;

    private static final int EVENTS_PER_READ = 16;

    private final String device;
    private final int line;
    private final long bias;
    private volatile int fd = -1;
    private volatile boolean closing;
    private volatile RuntimeException failure;
    private Thread watcher;

    LineInput(DigitalInputProvider provider, DigitalInputConfig config) {
      super(provider, config);
      this.device = "/dev/gpiochip" + config.bus();
      this.line = config.bcm();
      this.bias =
          switch (config.pull()) {
            case PULL_UP -> PinFlag.BIAS_PULL_UP.getValue();
            case PULL_DOWN -> PinFlag.BIAS_PULL_DOWN.getValue();
            case OFF -> PinFlag.BIAS_DISABLED.getValue();
          };
    }

    @Override
    public DigitalInput initialize(Context context) throws InitializeException {
      super.initialize(context);
      try {
        fd = LineRequests.input(device, line, bias);
      } catch (RuntimeException e) {
        // as an InitializeException, so Pi4J takes the line out of its registry again: a later try
        // on the same line is not refused as "already exists"
        throw new InitializeException(e);
      }
      watcher =
          Thread.ofPlatform()
              .daemon(true)
              .name("gpio-watch-" + device.substring(5) + "-" + line)
              .start(this::watch);
      return this;
    }

    @Override
    public DigitalState state() {
      RuntimeException f = failure;
      if (f != null) throw f;
      if (closing) throw new Pi4JException("Line " + line + " of " + device + " is closed");
      try {
        return LineRequests.read(fd) ? DigitalState.HIGH : DigitalState.LOW;
      } catch (RuntimeException e) {
        failure = e;
        throw e;
      }
    }

    private void watch() {
      PollNative poll = new PollNative();
      FileDescriptorNative files = new FileDescriptorNative();
      short wanted = (short) (PollFlag.POLLIN | PollFlag.POLLPRI);
      try {
        while (!closing) {
          PollingData ready = poll.poll(new PollingData(fd, wanted, (short) 0), 1, POLL_MS);
          if (ready == null || closing) continue;
          if ((ready.revents() & (PollFlag.POLLERR | PollFlag.POLLHUP | PollFlag.POLLNVAL)) != 0) {
            failure = new Pi4JException("The device stopped reporting events: No such device (19)");
            return;
          }
          if ((ready.revents() & wanted) == 0) continue;
          byte[] buffer =
              files.read(
                  fd, new byte[EVENT_BYTES * EVENTS_PER_READ], EVENT_BYTES * EVENTS_PER_READ);
          ByteBuffer b = ByteBuffer.wrap(buffer).order(ByteOrder.nativeOrder());
          for (int at = 0; at + EVENT_BYTES <= buffer.length; at += EVENT_BYTES) {
            long timestamp = b.getLong(at);
            if (timestamp == 0) continue; // the read filled less than the whole buffer
            int id = b.getInt(at + 8);
            DigitalState s = id == 1 ? DigitalState.HIGH : id == 2 ? DigitalState.LOW : null;
            if (s != null) dispatch(new DigitalStateChangeEvent<DigitalInput>(this, s));
          }
        }
      } catch (RuntimeException e) {
        if (!closing) failure = e;
      } finally {
        if (closing)
          closeOnce(); // a stop that gave up waiting for this thread left the descriptor to it
      }
    }

    /** Closes the line request once, by whichever of the stop and the watcher is last. */
    private void closeOnce() {
      int f;
      synchronized (this) {
        f = fd;
        fd = -1;
      }
      LineRequests.close(f);
    }

    @Override
    public DigitalInput shutdownInternal(Context context) throws ShutdownException {
      closing = true;
      Thread w = watcher;
      if (w != null) {
        try {
          w.join(2 * POLL_MS + 500);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      // Only once the watcher has ended, so no read meets a reused descriptor; if it has not ended
      // (a read that never returns), it closes the descriptor itself when it does.
      if (w == null || !w.isAlive()) closeOnce();
      return super.shutdownInternal(context);
    }
  }
}
