// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.bus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.node.NodeError;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;

/** Bytes in their three spellings, and nodes taking turns on a bus. */
class BusPartsTest {

  @Test
  void hexInEveryUsualSpelling() throws Exception {
    for (String s : List.of("1a 80", "0x1a,0x80", "1A80", "1a:80", " 0x1a 0x80 ", "1a-80")) {
      assertThat(Bytes.hex(s, "it")).as(s).containsExactly(0x1a, 0x80);
    }
    assertThat(Bytes.hex("0x1 2", "it")).containsExactly(1, 2);
    assertThat(Bytes.hex("", "it")).isEmpty();
    assertThatThrownBy(() -> Bytes.hex("1a8", "it")).hasMessageStartingWith("Not hex bytes in it");
    assertThat(Bytes.hex(new byte[] {0x1a, (byte) 0x80})).isEqualTo("1a 80");
  }

  @Test
  void nodesTakeTurnsInTheOrderTheyAskedAndOneWaitingTooLongIsRefusedInWords()
      throws Exception {
    String bus = "/dev/test-bus";
    ReentrantLock lock = new ReentrantLock(true);
    List<String> order = new CopyOnWriteArrayList<>();
    CountDownLatch holding = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Thread first =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (Turns.Turn t = Turns.take(lock, bus, "test bus")) {
                    order.add("first");
                    holding.countDown();
                    release.await(5, TimeUnit.SECONDS);
                  } catch (NodeError | InterruptedException e) {
                    order.add("first failed: " + e);
                  }
                });
    holding.await(5, TimeUnit.SECONDS);
    assertThatThrownBy(() -> Turns.take(lock, bus, "test bus", Duration.ofMillis(100)))
        .isInstanceOf(NodeError.class)
        .hasMessage(
            "The test bus /dev/test-bus was busy with other nodes for 100 ms, so this transfer was"
                + " not made. Nodes on one bus take turns; one of them may be sending a lot.");
    Thread second =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (Turns.Turn t = Turns.take(lock, bus, "test bus")) {
                    order.add("second");
                  } catch (NodeError e) {
                    order.add("second failed: " + e);
                  }
                });
    Thread.sleep(50);
    Thread third =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (Turns.Turn t = Turns.take(lock, bus, "test bus")) {
                    order.add("third");
                  } catch (NodeError e) {
                    order.add("third failed: " + e);
                  }
                });
    Thread.sleep(50);
    assertThat(order).containsExactly("first");
    release.countDown();
    first.join();
    second.join();
    third.join();
    assertThat(order).containsExactly("first", "second", "third");
  }
}
