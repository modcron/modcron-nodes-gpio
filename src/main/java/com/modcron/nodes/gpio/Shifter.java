// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * Clocks bytes out bit by bit on a data line and a clock line (and pulses a latch line after the
 * last bit): the pattern of SPI mode 0 or 3 done in software, write only. The lines are the bits of
 * one {@link LineSet}, so data and clock change together in one call to the kernel.
 *
 * <p>Per bit: one call sets the data and the clock to idle together; after half a bit period one
 * call moves the clock away from idle (the edge where the chip reads the data); after half a bit
 * period the next call follows. Every wait starts when the call before it has returned, so no level
 * ever lasts less than half a bit period: the rate is never faster than set, only slower when the
 * calls themselves are slow.
 */
final class Shifter {

  /** The bit of the data line in a {@link LineSet}. */
  static final long DATA = 1;

  /** The bit of the clock line. */
  static final long CLOCK = 2;

  /** The bit of the latch line (the set has only two lines without a latch). */
  static final long LATCH = 4;

  /** The longest a frame may take: a frame that would take longer is refused before it starts. */
  static final double MAX_SECONDS = 10;

  /**
   * What a frame is clocked with.
   *
   * @param msbFirst the most significant bit of each byte first
   * @param clockIdleHigh the clock rests high (SPI mode 2 and 3); else low
   * @param hasLatch the latch line is used
   * @param latchPulseHigh the latch rests low and pulses high; else the reverse
   * @param hertz the highest bit rate
   */
  record Settings(
      boolean msbFirst,
      boolean clockIdleHigh,
      boolean hasLatch,
      boolean latchPulseHigh,
      int hertz) {

    /** Half a bit period: how long every level lasts at least. */
    long halfNanos() {
      return Math.max(1, Math.round(500_000_000d / hertz));
    }

    /** The lines the frame drives. */
    long mask() {
      return DATA | CLOCK | (hasLatch ? LATCH : 0);
    }

    /** The levels the lines rest at: clock idle, data low, latch at rest. */
    long idle() {
      return (clockIdleHigh ? CLOCK : 0) | (hasLatch && !latchPulseHigh ? LATCH : 0);
    }

    /** The shortest a frame of this many bytes can take, in seconds, at the set rate. */
    double seconds(int bytes) {
      long halves = 2L * 8 * bytes + (hasLatch ? 2 : 0);
      return halves * halfNanos() / 1e9;
    }
  }

  /** What was done. */
  record Done(int bytes, long nanos, long hertz) {}

  /** The node stopped, or the thread was interrupted, during a frame. */
  static final class Stopped extends Exception {
    Stopped() {
      super("stopped", null, false, false);
    }
  }

  /** The clock the waits are made by. */
  interface Pacer {
    long nanoTime();

    /** Waits at least this long, from now. */
    void pause(long nanos) throws Stopped;
  }

  /**
   * The real clock: waits under about 1 ms spin on {@link System#nanoTime()}; longer ones sleep (in
   * pieces, so that a stop is seen within 20 ms) and spin the last part.
   */
  static final class RealPacer implements Pacer {
    static final long SPIN_NANOS = 1_000_000;
    static final long PIECE_NANOS = 20_000_000;

    private final BooleanSupplier stopped;

    RealPacer(BooleanSupplier stopped) {
      this.stopped = stopped;
    }

    @Override
    public long nanoTime() {
      return System.nanoTime();
    }

    @Override
    public void pause(long nanos) throws Stopped {
      long deadline = System.nanoTime() + nanos;
      while (true) {
        if (stopped.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new Stopped();
        long left = deadline - System.nanoTime();
        if (left <= 0) return;
        if (left > SPIN_NANOS) {
          LockSupport.parkNanos(Math.min(left - SPIN_NANOS / 2, PIECE_NANOS));
        } else {
          Thread.onSpinWait();
        }
      }
    }
  }

  private final LineSet lines;
  private final Settings settings;
  private final Pacer pacer;

  Shifter(LineSet lines, Settings settings, Pacer pacer) {
    this.lines = lines;
    this.settings = settings;
    this.pacer = pacer;
  }

  /**
   * Clocks the bytes out. On return the clock and the data are at rest (and the latch has pulsed).
   * When stopped, the lines are put at rest before {@link Stopped} is thrown. A failure of the
   * lines themselves (a chip that has gone) is thrown as it is, the lines left as they were.
   */
  Done frame(byte[] bytes) throws Stopped {
    long half = settings.halfNanos();
    long mask = settings.mask();
    long idle = settings.idle();
    long clockActive = settings.clockIdleHigh() ? 0 : CLOCK;
    long clockIdle = idle & CLOCK;
    long start = pacer.nanoTime();
    long clocked;
    try {
      for (byte b : bytes) {
        for (int n = 0; n < 8; n++) {
          int shift = settings.msbFirst() ? 7 - n : n;
          long data = (b >> shift) & 1;
          lines.set(data | clockIdle, DATA | CLOCK);
          pacer.pause(half);
          lines.set(clockActive, CLOCK);
          pacer.pause(half);
        }
      }
      lines.set(clockIdle, DATA | CLOCK); // the clock back to idle, the data low
      clocked = pacer.nanoTime() - start;
      if (settings.hasLatch()) {
        pacer.pause(half);
        lines.set(settings.latchPulseHigh() ? LATCH : 0, LATCH);
        pacer.pause(half);
        lines.set(idle & LATCH, LATCH);
      }
    } catch (Stopped stopped) {
      lines.set(idle, mask);
      throw stopped;
    }
    long total = pacer.nanoTime() - start;
    long bits = 8L * bytes.length;
    long hertz = clocked <= 0 ? settings.hertz() : Math.round(bits * 1e9 / clocked);
    return new Done(bytes.length, total, hertz);
  }
}
