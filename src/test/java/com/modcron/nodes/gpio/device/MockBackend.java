// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.device;

import com.modcron.node.NodeError;
import com.modcron.nodes.gpio.LineSet;
import com.modcron.nodes.gpio.LineSetSource;
import com.pi4j.Pi4J;
import com.pi4j.context.Context;
import com.pi4j.io.IO;
import com.pi4j.io.gpio.digital.DigitalInput;
import com.pi4j.io.gpio.digital.DigitalInputConfig;
import com.pi4j.io.gpio.digital.DigitalOutput;
import com.pi4j.io.gpio.digital.DigitalOutputConfig;
import com.pi4j.io.gpio.digital.DigitalState;
import com.pi4j.plugin.mock.provider.gpio.digital.MockDigitalInput;
import com.pi4j.plugin.mock.provider.gpio.digital.MockDigitalInputProviderImpl;
import com.pi4j.plugin.mock.provider.gpio.digital.MockDigitalOutput;
import com.pi4j.plugin.mock.provider.gpio.digital.MockDigitalOutputProviderImpl;
import com.pi4j.plugin.mock.provider.i2c.MockI2CProviderImpl;
import com.pi4j.plugin.mock.provider.pwm.MockPwmProviderImpl;
import com.pi4j.plugin.mock.provider.spi.MockSpiProviderImpl;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The tests' backend: Pi4J's mock providers in place of the hardware (named by the system property
 * {@link Backend#TEST_BACKEND}, set for every test by the build). A device can be made to go away
 * ({@link #gone}): opening it is refused as on a server, and the inputs and outputs already made
 * fail as a line request of a vanished chip does.
 */
public final class MockBackend implements Backend, LineSetSource {

  /** Every context opened, newest last. */
  public static final List<Context> OPENED = new CopyOnWriteArrayList<>();

  /** Devices that have gone away. */
  public static final List<String> GONE = new CopyOnWriteArrayList<>();

  /** How many times a device was opened. */
  public static volatile int opens;

  /** Every request for several output lines made, newest last. */
  public static final List<FakeLines> LINE_SETS = new CopyOnWriteArrayList<>();

  /** Lines another program holds, by number: the words a request for one is refused in. */
  public static final Map<Integer, String> BUSY = new ConcurrentHashMap<>();

  /** Whether fake lines record each call (off for a flood: a frame is 65,000 calls). */
  public static volatile boolean recording = true;

  public static void reset() {
    recording = true;
    LINE_SETS.clear();
    BUSY.clear();
    OPENED.clear();
    GONE.clear();
    opens = 0;
  }

  public static void gone(String device, boolean gone) {
    if (gone) GONE.add(device);
    else GONE.remove(device);
  }

  @Override
  public Context open(Device device) throws NodeError {
    if (GONE.contains(device.path())) {
      throw new NodeError(
          "There is no " + device.kind() + " " + device.path() + " on this server.");
    }
    opens++;
    String path = device.path();
    Context c =
        Pi4J.newContextBuilder()
            .noAutoDetect()
            .noAutoInject()
            .disableShutdownHook()
            .add(
                new Inputs(path),
                new Outputs(path),
                new MockPwmProviderImpl(),
                new MockI2CProviderImpl(),
                new MockSpiProviderImpl())
            .build();
    OPENED.add(c);
    return c;
  }

  /** A fake chip's request for output lines: records every call, refuses as a real chip would. */
  @Override
  public LineSet outputs(String device, int[] lines, long initial) {
    if (GONE.contains(device)) throw gone();
    for (int line : lines) {
      String holder = BUSY.get(line);
      if (holder != null) throw new DeviceRefused(holder);
    }
    FakeLines made = new FakeLines(device, lines, initial);
    LINE_SETS.add(made);
    return made;
  }

  static RuntimeException gone() {
    return new com.pi4j.exception.Pi4JException(
        "Error during call to method 'call': No such device (19)");
  }

  /**
   * The lines of one request to a fake chip: the levels after every call (bit i for line i), and the
   * calls themselves, so a test can say what changed together.
   */
  public static final class FakeLines implements LineSet {
    public final String device;
    public final int[] lines;
    public final long initial;
    /** Each call as {values, mask}, as given. */
    public final List<long[]> calls = new CopyOnWriteArrayList<>();
    /** The levels of all the lines after each call. */
    public final List<Long> levels = new CopyOnWriteArrayList<>();
    /** The time of each call (System.nanoTime()). */
    public final List<Long> times = new CopyOnWriteArrayList<>();
    public volatile boolean closed;
    private volatile long now;

    public FakeLines(String device, int[] lines, long initial) {
      this.device = device;
      this.lines = lines;
      this.initial = initial;
      this.now = initial;
    }

    @Override
    public void set(long values, long mask) {
      if (closed) throw new IllegalStateException("The lines were let go");
      if (GONE.contains(device)) throw gone();
      synchronized (this) {
        now = (now & ~mask) | (values & mask);
        if (!recording) return;
        calls.add(new long[] {values, mask});
        levels.add(now);
        times.add(System.nanoTime());
      }
    }

    public long level() {
      return now;
    }

    @Override
    public void close() {
      closed = true;
    }

    /** The levels after each call, as text such as "d0c1". */
    public List<String> seen(int dataBit, int clockBit) {
      List<String> out = new ArrayList<>();
      for (long l : levels) out.add("d" + ((l >> dataBit) & 1) + "c" + ((l >> clockBit) & 1));
      return out;
    }
  }

  /** The mock input made on a line, in any context still open. */
  public static MockDigitalInput input(int line) {
    return find(DigitalInput.class, line)
        .map(MockDigitalInput.class::cast)
        .orElseThrow(() -> new AssertionError("No input on line " + line));
  }

  /** The mock output made on a line, in any context still open. */
  public static MockDigitalOutput output(int line) {
    return find(DigitalOutput.class, line)
        .map(MockDigitalOutput.class::cast)
        .orElseThrow(() -> new AssertionError("No output on line " + line));
  }

  public static boolean hasIo(int line) {
    return find(IO.class, line).isPresent();
  }

  private static <T> Optional<T> find(Class<T> type, int line) {
    for (int i = OPENED.size() - 1; i >= 0; i--) {
      Context c = OPENED.get(i);
      try {
        for (Object io : c.registry().all().values()) {
          if (type.isInstance(io) && bcm(io) == line) return Optional.of(type.cast(io));
        }
      } catch (RuntimeException shutDown) {
        // a context already shut down
      }
    }
    return Optional.empty();
  }

  private static int bcm(Object io) {
    if (io instanceof DigitalInput in) return in.config().bcm();
    if (io instanceof DigitalOutput out) return out.config().bcm();
    return -1;
  }

  /** Mock inputs that fail once their device has gone. */
  static final class Inputs extends MockDigitalInputProviderImpl {
    private final String device;

    Inputs(String device) {
      this.device = device;
    }

    @Override
    public DigitalInput create(DigitalInputConfig config) {
      Input input = new Input(this, config, device);
      context.registry().add(input);
      return input;
    }
  }

  static final class Input extends MockDigitalInput {
    private final String device;

    Input(Inputs provider, DigitalInputConfig config, String device) {
      super(provider, config);
      this.device = device;
    }

    @Override
    public DigitalState state() {
      if (GONE.contains(device)) {
        throw new com.pi4j.exception.Pi4JException(
            "Error during call to method 'call': No such device (19)");
      }
      return super.state();
    }
  }

  /** Mock outputs that fail once their device has gone. */
  static final class Outputs extends MockDigitalOutputProviderImpl {
    private final String device;

    Outputs(String device) {
      this.device = device;
    }

    @Override
    public DigitalOutput create(DigitalOutputConfig config) {
      Output output = new Output(this, config, device);
      context.registry().add(output);
      return output;
    }
  }

  static final class Output extends MockDigitalOutput {
    private final String device;

    Output(Outputs provider, DigitalOutputConfig config, String device) {
      super(provider, config);
      this.device = device;
    }

    @Override
    public DigitalOutput state(DigitalState state) throws com.pi4j.io.exception.IOException {
      if (GONE.contains(device)) {
        throw new com.pi4j.exception.Pi4JException(
            "Error during call to method 'call': No such device (19)");
      }
      return super.state(state);
    }
  }
}
