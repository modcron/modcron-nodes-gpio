// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.pwm;

import com.pi4j.io.gpio.digital.DigitalOutput;
import com.pi4j.io.gpio.digital.DigitalState;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * Pulse width modulation done by the plugin: a thread of its own sets an output line high for the
 * duty's share of each period and low for the rest. Its timing is the operating system's: on an
 * idle Raspberry Pi a level change comes up to about a tenth of a millisecond late, more when the
 * machine is busy, so it suits LEDs, fans, buzzers and slow servos, not timing-critical signals.
 *
 * <p>A duty of 0 % or 100 % holds the line low or high and the thread sleeps. A change of frequency
 * or duty starts a new period at once.
 */
final class SoftwarePwm implements AutoCloseable {

  /** The slowest and fastest frequencies taken. */
  static final double MIN_HERTZ = 0.1;

  static final double MAX_HERTZ = 1000;

  private final DigitalOutput out;
  private final Consumer<RuntimeException> onFailure;
  private final Thread thread;

  private volatile double hertz;
  private volatile double duty; // percent, 0 to 100
  private final AtomicLong changes = new AtomicLong(); // counts set() calls; the thread sees each
  private volatile boolean closed;
  private volatile long periods;

  /**
   * Starts the thread with the line low until {@link #set} is called.
   *
   * @param name the thread's name, such as "modcron-pwm-18"
   * @param onFailure called once, on the thread, when setting the line fails; the thread then ends
   */
  SoftwarePwm(DigitalOutput out, String name, Consumer<RuntimeException> onFailure) {
    this.out = out;
    this.onFailure = onFailure;
    this.hertz = 100;
    this.duty = 0;
    // a platform thread: virtual threads share carriers and would add their own lateness
    this.thread = Thread.ofPlatform().daemon().name(name).unstarted(this::run);
    thread.start();
  }

  /** Runs the line at a frequency and duty from now on. */
  void set(double hertz, double dutyPercent) {
    this.hertz = hertz;
    this.duty = dutyPercent;
    changes.incrementAndGet();
    LockSupport.unpark(thread);
  }

  double hertz() {
    return hertz;
  }

  double duty() {
    return duty;
  }

  /** How many whole periods have been made: for tests. */
  long periods() {
    return periods;
  }

  /** Stops the thread (waiting up to 1 s for it); the line is left at its last level. */
  @Override
  public void close() {
    closed = true;
    LockSupport.unpark(thread);
    if (Thread.currentThread() == thread) return;
    try {
      thread.join(1000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void run() {
    try {
      Boolean level = null; // what the line was last set to
      while (!closed) {
        long seen = changes.get();
        double d = duty;
        double f = hertz;
        if (d <= 0 || d >= 100) {
          boolean high = d >= 100;
          if (level == null || level != high) {
            out.state(high ? DigitalState.HIGH : DigitalState.LOW);
            level = high;
          }
          while (!closed && seen == changes.get()) LockSupport.park(this);
          continue;
        }
        long period = Math.round(1_000_000_000d / f);
        long high = Math.round(period * d / 100);
        long start = System.nanoTime();
        while (!closed && seen == changes.get()) {
          out.state(DigitalState.HIGH);
          level = true;
          if (!sleepUntil(start + high, seen)) break;
          out.state(DigitalState.LOW);
          level = false;
          if (!sleepUntil(start + period, seen)) break;
          periods++;
          start += period;
          long now = System.nanoTime();
          if (now - start > period) start = now; // fell a whole period behind: start afresh
        }
      }
    } catch (RuntimeException e) {
      if (!closed) onFailure.accept(e);
    }
  }

  /** Sleeps until a time, or until closed or changed; true if the time was reached. */
  private boolean sleepUntil(long deadline, long seen) {
    while (true) {
      if (closed || seen != changes.get()) return false;
      long left = deadline - System.nanoTime();
      if (left <= 0) return true;
      LockSupport.parkNanos(this, left);
    }
  }
}
