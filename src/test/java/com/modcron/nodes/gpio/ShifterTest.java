// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.nodes.gpio.Shifter.Settings;
import com.modcron.nodes.gpio.Shifter.Stopped;
import com.modcron.nodes.gpio.device.MockBackend.FakeLines;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The shifting itself, on a fake chip and a fake clock: the exact levels after each call, both bit
 * orders and idle levels, the latch, and that nothing is ever faster than set.
 */
class ShifterTest {

  static final long D = Shifter.DATA;
  static final long C = Shifter.CLOCK;
  static final long L = Shifter.LATCH;

  /** A clock that moves only when asked to wait or when a call is made: the calls cost 2 µs. */
  static final class FakeClock implements Shifter.Pacer {
    long now;
    final List<Long> pauses = new ArrayList<>();
    int stopAfter = Integer.MAX_VALUE;

    @Override
    public long nanoTime() {
      return now;
    }

    @Override
    public void pause(long nanos) throws Stopped {
      if (pauses.size() >= stopAfter) throw new Stopped();
      pauses.add(nanos);
      now += nanos;
    }
  }

  /** A fake chip whose calls take time on a fake clock. */
  static FakeLines lines(long initial) {
    return new FakeLines("/dev/gpiochip0", new int[] {23, 24, 5}, initial);
  }

  static Settings plain(boolean msb, boolean idleHigh) {
    return new Settings(msb, idleHigh, false, true, 100_000);
  }

  @Test
  void theExactLevelsAfterEachCallForOneByteMostSignificantBitFirstClockIdleLow() throws Exception {
    FakeLines fake = lines(0);
    new Shifter(fake, plain(true, false), new FakeClock()).frame(new byte[] {(byte) 0xA5});
    // each bit: data and clock-at-idle together, then the clock up; at the end clock and data low
    assertThat(fake.seen(0, 1))
        .containsExactly(
            "d1c0", "d1c1", "d0c0", "d0c1", "d1c0", "d1c1", "d0c0", "d0c1",
            "d0c0", "d0c1", "d1c0", "d1c1", "d0c0", "d0c1", "d1c0", "d1c1", "d0c0");
  }

  @Test
  void leastSignificantBitFirstAndClockIdleHigh() throws Exception {
    FakeLines fake = lines(C);
    new Shifter(fake, plain(false, true), new FakeClock()).frame(new byte[] {(byte) 0xA5});
    // 0xA5 = 10100101: least significant first is 1 0 1 0 0 1 0 1; the clock rests high and falls
    assertThat(fake.seen(0, 1))
        .containsExactly(
            "d1c1", "d1c0", "d0c1", "d0c0", "d1c1", "d1c0", "d0c1", "d0c0",
            "d0c1", "d0c0", "d1c1", "d1c0", "d0c1", "d0c0", "d1c1", "d1c0", "d0c1");
  }

  @Test
  void dataAndClockChangeTogetherInOneCall() throws Exception {
    FakeLines fake = lines(0);
    new Shifter(fake, plain(true, false), new FakeClock()).frame(new byte[] {0x01, (byte) 0xFE});
    // 16 bits: two calls each, then the end; the first call of every bit sets both lines
    assertThat(fake.calls).hasSize(2 * 16 + 1);
    for (int bit = 0; bit < 16; bit++) {
      assertThat(fake.calls.get(2 * bit)[1]).as("bit " + bit).isEqualTo(D | C);
      assertThat(fake.calls.get(2 * bit + 1)[1]).as("bit " + bit).isEqualTo(C);
    }
    assertThat(fake.calls.get(32)[1]).isEqualTo(D | C);
  }

  @Test
  void aChipReadsTheBytesBackAtEveryEdgeInEveryOrderAndIdle() throws Exception {
    byte[] bytes = {0x00, 0x01, (byte) 0x80, (byte) 0xA5, (byte) 0xFF, 0x3C};
    for (boolean msb : new boolean[] {true, false}) {
      for (boolean idleHigh : new boolean[] {false, true}) {
        FakeLines fake = lines(idleHigh ? C : 0);
        new Shifter(fake, plain(msb, idleHigh), new FakeClock()).frame(bytes);
        assertThat(FrameBits.read(fake, idleHigh))
            .as("msb " + msb + ", idle high " + idleHigh)
            .isEqualTo(FrameBits.bits(bytes, msb));
      }
    }
  }

  @Test
  void anApa102FrameForEightPixelsGivesTheExpectedBitStream() throws Exception {
    byte[] frame = FrameBits.blinkt();
    assertThat(frame).hasSize(4 + 8 * 4 + 4);
    assertThat(frame[0]).isZero();
    assertThat(frame[4] & 0xff).isEqualTo(0xE7); // 0xE0 | brightness 7
    assertThat(frame[frame.length - 1] & 0xff).isEqualTo(0xFF);
    FakeLines fake = lines(0);
    new Shifter(fake, plain(true, false), new FakeClock()).frame(frame);
    assertThat(FrameBits.read(fake, false)).hasSize(320).isEqualTo(FrameBits.bits(frame, true));
    // the first 32 bits are the start frame and the last 32 the end frame
    assertThat(FrameBits.read(fake, false)).startsWith("0".repeat(32)).endsWith("1".repeat(32));
    assertThat(fake.level()).as("data low, clock low afterwards").isZero();
  }

  @Test
  void theLatchPulsesOnceAfterTheLastBitAndRestsAtItsLevel() throws Exception {
    for (boolean pulseHigh : new boolean[] {true, false}) {
      long rest = pulseHigh ? 0 : L;
      FakeLines fake = new FakeLines("/dev/gpiochip0", new int[] {23, 24, 5}, rest);
      Settings s = new Settings(true, false, true, pulseHigh, 100_000);
      FakeClock clock = new FakeClock();
      new Shifter(fake, s, clock).frame(new byte[] {0x5A});
      int n = fake.levels.size();
      assertThat(n).isEqualTo(2 * 8 + 1 + 2);
      for (int i = 0; i < n - 2; i++) {
        assertThat(fake.levels.get(i) & L).as("latch before the end, call " + i).isEqualTo(rest);
      }
      assertThat(fake.levels.get(n - 2) & L).as("pulse").isEqualTo(pulseHigh ? L : 0);
      assertThat(fake.levels.get(n - 1) & L).as("rest again").isEqualTo(rest);
      // a pause of half a period on each side of the pulse
      assertThat(clock.pauses).hasSize(2 * 8 + 2).allMatch(p -> p == s.halfNanos());
      // the latch is the last of the three lines taken
      assertThat(fake.calls.get(n - 2)[1]).isEqualTo(L);
    }
  }

  @Test
  void everyLevelLastsAtLeastHalfABitPeriodSoTheRateIsNeverFasterThanSet() throws Exception {
    int[] rates = {1, 100, 100_000, 1_000_000};
    for (int hertz : rates) {
      Settings s = new Settings(true, false, false, true, hertz);
      FakeClock clock = new FakeClock();
      Shifter.Done done = new Shifter(lines(0), s, clock).frame(new byte[] {1, 2, 3});
      assertThat(clock.pauses).hasSize(2 * 24).allMatch(p -> p >= 500_000_000d / hertz - 1);
      assertThat(done.hertz()).as(hertz + " Hz").isLessThanOrEqualTo(hertz);
      assertThat(done.nanos()).isGreaterThanOrEqualTo(Math.round(24 * 1e9 / hertz) - 24);
    }
    assertThat(new Settings(true, false, false, true, 100_000).halfNanos()).isEqualTo(5_000);
  }

  @Test
  void aStopEndsTheFrameWithTheLinesAtRest() {
    for (boolean idleHigh : new boolean[] {false, true}) {
      FakeLines fake = lines(idleHigh ? C : 0);
      FakeClock clock = new FakeClock();
      clock.stopAfter = 7;
      Settings s = plain(true, idleHigh);
      assertThat(
              org.assertj.core.api.Assertions.catchThrowable(
                  () -> new Shifter(fake, s, clock).frame(new byte[] {(byte) 0xFF})))
          .isInstanceOf(Stopped.class);
      assertThat(fake.level()).as("at rest").isEqualTo(s.idle());
    }
  }

  @Test
  void theBoundIsCountedFromTheBitsAtTheRateSet() {
    // 4096 bytes at 100 Hz: 32768 bits, 327.68 s: the design's own example
    Settings s = new Settings(true, false, false, true, 100);
    assertThat(s.seconds(4096)).isCloseTo(327.68, org.assertj.core.data.Offset.offset(0.001));
    assertThat(ShiftOut.duration(s.seconds(4096))).isEqualTo("5.5 minutes");
    // the largest frame the default rate allows is well under the bound
    assertThat(new Settings(true, false, false, true, 100_000).seconds(4096)).isLessThan(1);
    // exactly at the bound: 10 s is allowed, a bit more is not
    assertThat(new Settings(true, false, false, true, 8).seconds(10)).isLessThanOrEqualTo(10);
    assertThat(new Settings(true, false, false, true, 7).seconds(10)).isGreaterThan(10);
  }

  @Test
  void theRealClockNeverReturnsEarlyAndSeesAStop() throws Exception {
    Shifter.RealPacer pacer = new Shifter.RealPacer(() -> false);
    for (long nanos : new long[] {2_000, 300_000, 3_000_000, 30_000_000}) {
      long t = System.nanoTime();
      pacer.pause(nanos);
      assertThat(System.nanoTime() - t).as(nanos + " ns").isGreaterThanOrEqualTo(nanos);
    }
    boolean[] stop = {false};
    Shifter.RealPacer stoppable = new Shifter.RealPacer(() -> stop[0]);
    Thread.ofPlatform().start(() -> {
      try {
        Thread.sleep(50);
      } catch (InterruptedException ignored) {
      }
      stop[0] = true;
    });
    long t = System.nanoTime();
    assertThat(
            org.assertj.core.api.Assertions.catchThrowable(() -> stoppable.pause(5_000_000_000L)))
        .isInstanceOf(Stopped.class);
    assertThat((System.nanoTime() - t) / 1e6).as("ms until the stop was seen").isLessThan(500);
  }

  @Test
  void aFrameOnTheRealClockTakesAtLeastItsBitsAtTheRate() throws Exception {
    FakeLines fake = lines(0);
    Settings s = new Settings(true, false, false, true, 20_000);
    Shifter.Done done =
        new Shifter(fake, s, new Shifter.RealPacer(() -> false)).frame(new byte[] {1, 2, 3, 4});
    assertThat(done.nanos()).isGreaterThanOrEqualTo(32 * 50_000L);
    assertThat(done.hertz()).isLessThanOrEqualTo(20_000);
    // and measured on the fake's own call times: no level shorter than half a period
    for (int i = 1; i < fake.times.size() - 1; i++) {
      assertThat(fake.times.get(i) - fake.times.get(i - 1)).as("gap " + i).isGreaterThanOrEqualTo(25_000L);
    }
    // Only lower bounds above: how much slower a loaded machine is cannot be asserted. How close
    // the rate comes to the one set is asserted on a clock the test controls.
    Shifter.Done exact =
        new Shifter(lines(0), s, new FakeClock()).frame(new byte[] {1, 2, 3, 4});
    assertThat(exact.nanos()).isEqualTo(32 * 50_000L);
    assertThat(exact.hertz()).isEqualTo(20_000);
  }
}
