# modcron-nodes-gpio

GPIO nodes for [Modcron](https://github.com/modcron), for a Raspberry Pi or any Linux board with a GPIO character
device: **GPIO In** (a Modcron message per edge of a line), **GPIO Out** (set a line high or low), **PWM Out**
(software PWM on a line), **I2C Read** and **I2C Write**, **SPI Transfer**, and **Shift Out** (a byte array clocked
out on two lines of your choice, such as an LED strip's data and clock). Plugin id
`modcron-nodes-gpio`. The words the plugin uses are in [GLOSSARY.md](GLOSSARY.md), and the decisions behind its less
obvious rules are in [docs/adr/](docs/adr/).

| Type | Name | What it is |
|---|---|---|
| `gpio-in` | GPIO In | a trigger: one Modcron message per edge of a line |
| `gpio-out` | GPIO Out | sets a line high or low for each Modcron message |
| `gpio-chip` | GPIO chip | the service: the chip's device, `/dev/gpiochip0` on a Raspberry Pi |
| `pwm-out` | PWM Out | software PWM on a line, the duty from each Modcron message or fixed |
| `i2c-read` | I2C Read | reads bytes from a device on an I2C bus, from a register or straight |
| `i2c-write` | I2C Write | writes bytes to a device on an I2C bus |
| `i2c-bus` | I2C bus | the service: the bus's device, `/dev/i2c-1` on a Raspberry Pi |
| `spi-transfer` | SPI Transfer | one SPI transfer: bytes out, as many bytes back |
| `spi-device` | SPI device | the service: `/dev/spidevB.C` with the device's mode and speed |
| `shift-out` | Shift Out | clocks the bytes of a Modcron message out bit by bit on a data line and a clock line |

**Status: beta, tried on a Raspberry Pi 5** (Raspberry Pi OS, arm64, the server in a container with a 512 MB limit).
Checked there with jumper wires between lines: GPIO In's edges, debounce, pull up and pull down, a burst of 1179 edges
in 10 seconds with none left out; GPIO Out's levels; a line held by another program or by the kernel, said in words, and
taken up again once another program let it go; a second node on a line refused; SPI Transfer in all four modes at 0.1 to
8 MHz, and with nothing on the device's input line; PWM Out at 50 to 500 Hz with the duty measured, and its level at
stop; I2C Read on the board's fan controller, matching i2cget, and a missing device said in words. Before that, and
still in each build, the nodes are tested against stand-ins: Pi4J's mock provider in place of the chip, and the plugin's
own calls to the kernel against devices that are no GPIO chip. Shift Out: tried on a Raspberry Pi 5 with a Pimoroni Blinkt! (frame times, refusals, lines at stop); pixel colours not yet confirmed. Not tried on hardware yet: I2C Write.

## How it is built

- **On [Pi4J](https://pi4j.com) 4 and Java's Foreign Function & Memory API.** No JNI and no native library in the jar:
  the plugin calls the C library already on the system. It uses Pi4J's I/O model and its FFM bindings to the Linux
  GPIO character device (version 2), with **providers of its own** ([ADR 0001](docs/adr/0001-own-providers-on-pi4j-bindings.md)):
  Pi4J's own FFM providers check group *names* that a container does not have.
- **Needs native access.** Java lets code call native code only when the JVM is started with the flag
  `--enable-native-access=ALL-UNNAMED` (plugins are loaded as unnamed modules). The server gives it, and lets this plugin
  use it, when the server setting `modcron.plugins.native-access` (environment variable `MODCRON_PLUGINS_NATIVE_ACCESS`)
  names `modcron-nodes-gpio`; the container image then adds the flag itself. Without it the server does not start
  the plugin's nodes and says so, naming the setting.
- **Native libraries:** none in the jar, and none loaded but the system's C library. libgpiod is not needed.
- **Needs Node API 0.10** (a server that has it; 0.8 was the first with the native-access setting).
- **Build:** Java 26 or newer and Maven, with the Node API in your local Maven repository. `mvn verify` runs the tests,
  which need Modcron's engine and test harness (not public yet).
  The pom pins the Node API this plugin is built for (0.9); to run the tests against an engine built on a newer one, give
  that version too: `mvn verify -Dmodcron.node-api.version=<the engine's Node API>`. The tests on the pinned 0.9 under a newer
  engine fail with `NoSuchMethodError` or `NoSuchFieldError`: that is the mix, not the plugin.

## Raspberry Pi: Modcron in Docker

Nothing privileged is needed. The container gets the device and the device's group, and the server allows the plugin
native access. On the Pi, find the group of the GPIO chip:

```sh
stat -c '%g %n' /dev/gpiochip0      # e.g. "986 /dev/gpiochip0": 986 is the gpio group's id
getent group gpio                   # the same number, by the group's name
```

The number differs from one system to the next: use yours. The same goes for `/dev/i2c-1` (group `i2c`) and
`/dev/spidev0.0` (group `spi`) if you use the I2C or SPI nodes; leave out what you do not use.

Then, in `compose.yaml`:

```yaml
services:
  modcron:
    image: ghcr.io/modcron/modcron:edge
    devices:
      - /dev/gpiochip0:/dev/gpiochip0       # the 40-pin header: GPIO In, GPIO Out, PWM Out
      - /dev/i2c-1:/dev/i2c-1               # only for the I2C nodes (I2C switched on in raspi-config)
      - /dev/spidev0.0:/dev/spidev0.0       # only for the SPI nodes (SPI switched on in raspi-config)
    group_add:
      - "986"                                # gpio: the number stat printed, in quotes
      - "988"                                # i2c   (stat -c %g /dev/i2c-1)
      - "989"                                # spi   (stat -c %g /dev/spidev0.0)
    environment:
      MODCRON_PLUGINS_NATIVE_ACCESS: modcron-nodes-gpio
```

- **The group by number.** The image runs as user 10001 with no entry in `/etc/passwd`; a group added by number is
  enough for the kernel. A group *name* would not exist inside the container.
- **Never `privileged: true`**, and no `/sys` or `/dev` mounted whole: only the device a flow needs.
- **Which chip.** On every Raspberry Pi with a current Raspberry Pi OS the header is `/dev/gpiochip0` (on a Raspberry
  Pi 5 the RP1 chip, 54 lines, of which 0 to 27 are the header). Older Pi 5 kernels called it `/dev/gpiochip4`, which is
  now a link to `/dev/gpiochip0`. `gpioinfo` (package `gpiod`) lists the chips and their lines, and
  shows which lines are in use and by whom (Modcron's lines show as `modcron`).
- **Without Docker** (the server's jar run by a user of its own): add that user to the `gpio` group, name
  `modcron-nodes-gpio` in the setting `modcron.plugins.native-access`, and start the JVM with
  `--enable-native-access=ALL-UNNAMED` (the image adds that flag itself when the setting names a plugin).

When something is missing, the node says what: no device ("pass it in: devices: ..."), no permission ("group_add:
[\"986\"]", with the device's real group), no native access (the setting), a line in use (by which program or node).

## The GPIO chip service (`gpio-chip`)

| Field | Meaning |
|---|---|
| Device | `/dev/gpiochip0` (the default) or another `/dev/gpiochipN` |

Every GPIO node names a chip service and a line on it.

## Lines

Lines are named by their **BCM number** (GPIO17 is line 17), never by the header pin. Each line field's help lists the
header too:

```
                 3.3V  (1) (2)  5V
     line 2  SDA   2   (3) (4)  5V
     line 3  SCL   3   (5) (6)  GND
                   4   (7) (8)  14  TXD
                  GND  (9) (10) 15  RXD
                  17  (11) (12) 18
                  27  (13) (14) GND
                  22  (15) (16) 23
                 3.3V (17) (18) 24
                  10  (19) (20) GND
                   9  (21) (22) 25
                  11  (23) (24) 8
                  GND (25) (26) 7
      (HAT memory) 0  (27) (28) 1  (HAT memory)
                   5  (29) (30) GND
                   6  (31) (32) 12
                  13  (33) (34) GND
                  19  (35) (36) 16
                  26  (37) (38) 20
                  GND (39) (40) 21
```

Pin 1 is the square pad, at the end of the header away from the USB ports. **Lines work at 3.3 V: 5 V on a line
damages the Pi.** Lines 2 and 3 have fixed pull-up resistors and are the I2C bus: when I2C is on (a fan or HAT on it,
say) the kernel holds them and a node naming them says so (in use by 'kernel'). Lines 0 and 1 are for a HAT's memory,
best left alone. Lines 14 and 15 are the serial port, 7 to 11 SPI 0, when those are on. On a Raspberry Pi 5, chip lines
28 to 53 are the board's own (fan, PCIe, USB, camera): never use them.

**One node per line.** A line is held by the node using it while the node runs: a second node of the server naming the
same line refuses to start, naming the first. A line another program or a kernel driver holds (one an overlay in
`config.txt` switched on, say) is refused with the holder's name.

## GPIO In

One Modcron message per edge of a line:

```json
{ "line": 17, "level": 1, "edge": "rising", "at": "2026-12-09T10:00:00.123Z", "chip": "/dev/gpiochip0" }
```

| Field | Meaning |
|---|---|
| Chip, Line | the chip service and the line's BCM number |
| Edges | `both` (default), `rising` (low to high), `falling` (high to low) |
| Pull resistor | `none` (default), `up`, `down`: the chip's own resistor on the line |
| Debounce (ms) | 0 (default) sends every edge; otherwise a new level must hold this long to be sent (20 to 50 for a button) |
| Send the level at start | also send the level once at start, with `edge: "initial"` |

- **Fast edges are left out, never held** ([ADR 0003](docs/adr/0003-edges-are-left-out-not-held.md)). Up to 1,024 edges
  wait for the flow; past that the node leaves the newest out, counts them, logs how many and raises its alarm (cleared
  after half a minute without one). An edge is never sent twice in a row with the same level.
- **A missing chip is an alarm, not a failure** ([ADR 0002](docs/adr/0002-a-node-refuses-to-start-only-for-a-mistake.md)).
  When the chip is not there, may not be opened, or another program holds the line, the node raises its alarm with the
  words and tries again every few seconds, then once a minute. If the chip goes away while the node runs (a USB GPIO
  board unplugged), the same. When the line is back, a change while it was away is sent as an edge.
- `at` is when the plugin saw the edge, on the server's clock.
- A trigger has no error output.

## GPIO Out

Sets a line high or low for each Modcron message, which then goes on by `out`.

| Field | Meaning |
|---|---|
| Chip, Line | the chip service and the line's BCM number |
| Level | `from the Modcron message` (default), `high`, `low`, `toggle` |
| Level path | where the level is (default `payload`): `true`/`false`, `1`/`0`, `"high"`/`"low"`, `"on"`/`"off"` |
| Initial level | `low` (default) or `high`, from the moment the node starts: the line is requested at that level, with no glitch |
| Level at stop | `low` (default), `high` or `leave as it is`, when the node stops; then the line is let go, and on a Raspberry Pi it keeps driving that level until something else sets it |
| Result path | optional: where to write `{line, level}`, the level read back from the line |

- A value that is not a level goes to the error output, in words.
- When the line cannot be set (the chip has gone, another program holds the line), the Modcron message goes to the
  error output with the words and the node raises its alarm; the next Modcron message tries again.
- **Not safe to simulate.** Simulated, it says what it would set and leaves the line alone.

## I2C

An **I2C bus** service (`i2c-bus`) names the bus; **I2C Read** (`i2c-read`) and **I2C Write** (`i2c-write`) talk to
one device address on it.

| Service field | Meaning |
|---|---|
| Bus | N in `/dev/i2c-N`; 1 (the default) is the 40-pin header of a Raspberry Pi (SDA pin 3, SCL pin 5) |

Switch I2C on first (`raspi-config`, or `dtparam=i2c_arm=on` in `config.txt`). In Docker, pass `/dev/i2c-1` in and add
its group, found as for the GPIO chip (`stat -c '%g %n' /dev/i2c-1`). `i2cdetect -y 1` (package `i2c-tools`) lists the
addresses that answer.

| Node field | Meaning |
|---|---|
| Bus, Address | the bus service and the device's 7-bit address, `0x1a` or `26` (0x03 to 0x77) |
| Register | optional: one byte (`0x80`, `128`) or two (`0x0102`, `258`; high byte first), written first in the same transfer; may be a template such as `{{payload.register}}` |
| Length (Read) | how many bytes to read, 1 (default) to 4096 |
| Write as (Read) | `array of numbers` (default, `[55, 255]`), `hex text` (`"37 ff"`) or `attachment` (`application/octet-stream`) |
| Result path / Attachment (Read) | where the bytes go: a path (default `payload`) or an attachment's name |
| Bytes from (Write) | `the Modcron message (array or hex)` at the data path (default `payload`), `an attachment`, or `fixed (hex)` |

- **Write-then-read is one transfer.** A read with a register writes the register and reads with a repeated start,
  in one `I2C_RDWR` call: no stop between them, and no other transfer can come between.
- **Bytes** in a Modcron message are an array of numbers 0 to 255 (`[26, 128]`) or hex text, with or without `0x`
  and separators (`"1a 80"`, `"0x1a,0x80"`, `"1A80"`). Anything else goes to the error output, in words.
- **At most 4096 bytes in one transfer**, said in words past it; most devices take far fewer.
- **Nodes at one address share it and take turns** with every other node on the bus, one transfer at a time, in the
  order they asked. A node that waits more than 5 s for its turn goes to the error output, in words.
- **No device at the address** (no acknowledge) goes to the error output: "No device answered at 0x1a on /dev/i2c-1.
  Check the address, the wiring and the device's power …". A bus that is not there or may not be opened is an alarm,
  and each Modcron message tries again ([ADR 0002](docs/adr/0002-a-node-refuses-to-start-only-for-a-mistake.md)).
- **Simulated, both leave the bus alone** (I2C Read reads nothing either: on some devices a read changes their
  state) and say what they would do; the Modcron message goes on unchanged.

## SPI

An **SPI device** service (`spi-device`) names a bus and chip select with the device's mode and speed; **SPI
Transfer** (`spi-transfer`) makes one transfer with it per Modcron message.

| Service field | Meaning |
|---|---|
| Bus, Chip select | B and C in `/dev/spidevB.C`; 0 and 0 by default. On a Raspberry Pi's header: MOSI pin 19, MISO pin 21, SCLK pin 23, chip select 0 pin 24, chip select 1 pin 26 |
| Mode | 0 (default) to 3, from the device's data sheet (CPOL, CPHA) |
| Speed (Hz) | 1000000 (default); 1 kHz to 50 MHz. The controller uses the nearest speed it can make at or below |

Switch SPI on first (`raspi-config`, or `dtparam=spi=on` in `config.txt`), then pass `/dev/spidev0.0` into the
container with its group, as above.

| Node field | Meaning |
|---|---|
| SPI device | the service |
| Bytes from | `the Modcron message (array or hex)` at the data path (default `payload`), `an attachment`, or `fixed (hex)` |
| Write as | `array of numbers` (default), `hex text` or `attachment`: the bytes that came back |
| Result path / Result attachment | where they go |

- **Full duplex:** as many bytes come back as were sent. To read a device that only answers, send as many `00` bytes
  as it answers (`fixed (hex)`: `"00 00"`).
- **SPI cannot tell a missing device**: it has no answer like I2C's. With nothing on MISO the bytes back are what
  the line reads, all `00` on a Raspberry Pi, and no error. A device that says who it is (an ID register) can be read
  to check it is there.
- **At most 4096 bytes in one transfer**: the Linux SPI driver's own buffer (`spidev`'s `bufsiz`).
- **One device per chip select.** Nodes on one SPI device share it and take turns, as on I2C. Two services naming
  the same `/dev/spidevB.C` with another mode or speed are a mistake: the second node refuses to start, naming the
  first. The mode is set again before each transfer, since other programs may use the device too.
- **Simulated, it sends nothing** and says what it would send.

## Shift Out

**Shift Out** (`shift-out`) clocks the bytes of a Modcron message out, bit by bit, on a **data line** and a **clock
line** of your choice, in one go: for chips that take a clocked bit stream but are wired to lines that are not the SPI
pins. LED strips (APA102, such as the Pimoroni Blinkt!, and DotStar), shift registers (74HC595) and the like. It is
software SPI, write only. One Modcron message is one frame; the message then goes on by `out`. The first use was a
Blinkt!: its 8 pixels' frame is 40 bytes, one Modcron message and a few milliseconds, where GPIO Out needs one
message for every level change (960 of them, over 8 seconds).

| Field | Meaning |
|---|---|
| Chip | the GPIO chip service |
| Data line, Clock line | BCM numbers, different from each other (a Blinkt! on a Raspberry Pi: data 23, clock 24) |
| Latch line | optional: after the last bit it gives one pulse, for chips that show what was shifted in only then (a 74HC595's RCLK). It pulses for half a bit period |
| Latch pulse | `high` (default: the latch rests low, pulses high) or `low` |
| Bit order | `most significant bit first` (default) or `least significant bit first` |
| Clock idle level | `low` (default: SPI mode 0, as APA102, 74HC595 and WS2801 want) or `high` |
| Bit rate (Hz) | the highest rate bits are clocked at: 20000 (default), 1 to 1000000. If a strip lights only partly or shows wrong colours, lower it |
| Bytes from, Data path, Attachment, Bytes | as SPI Transfer: an array of numbers 0 to 255 or hex text at a path of the Modcron message (default `payload`), an attachment, or fixed hex |
| Result path | where `{sent, bits, milliseconds, hertz}` is written (default `payload`); empty keeps the Modcron message as it is |

- **The result says what was done:** `sent` bytes, `bits`, the `milliseconds` the frame took, and the `hertz` reached.
- **How a bit goes out.** The data is set while the clock is at its idle level, and the chip reads it on the edge away
  from idle. Each bit is two calls into the kernel: data and clock to idle together, then the clock away from idle.
  After the last bit the clock is back at idle and the data low, then the latch pulses if there is one.
- **The rate is a ceiling.** Every level lasts at least half a bit period, so bits are never clocked faster than set.
  Each call into the kernel takes a few microseconds on a Raspberry Pi, so at the top of the range the rate reached is
  lower than the rate set; the result says what it was. At the default 20 kHz a frame of 40 bytes takes about 17 milliseconds.
  Waits under 1 ms are made by spinning (a busy thread for those milliseconds); longer ones sleep.
- **At most 4096 bytes in a frame**, and a frame that would take **more than 10 seconds** at the bit rate is refused
  before anything is clocked, in words ("4096 bytes at 100 Hz would take 5.5 minutes; at most 10 seconds per Modcron
  message"). Frames go one at a time: a Modcron message that arrives while one is going waits its turn.
- **The lines are taken once, at start, in one request to the kernel**, so that data and clock can change in one
  call, and held while the node runs: clock at its idle level, data low, latch at rest. **They keep those levels after
  the node stops**: the node sets them once more, then lets go, and on a Raspberry Pi they go on driving them until
  something else sets them (`pinctrl get 23,24` shows it). Do not rely on the level a line rests at before the node
  starts: a board may pull a line up or down on its own.
- **Refused in words, as the other GPIO nodes do:** a line held by another node (named), by another program or by the
  kernel; no chip; no permission; no native access. A node that cannot take its lines at start raises its alarm
  ("Not taking data line 23 … and clock line 24 …: <why>") and each Modcron message tries to take them again; the
  first one after the cause is gone takes them (the node log then says "Holding …") and is sent. The same line named twice is refused when the node starts.
- **If the chip goes while a frame is going**, the Modcron message goes to the error output saying the frame may have
  been sent in part: check before sending it again.
- **A stop waits for the frame in progress** (the server stops a node only after the Modcron message it is handling is
  done): at most 10 seconds, usually milliseconds. Then the lines are put at rest and let go.
- **Not safe to simulate.** Simulated, it clocks nothing and says what it would send.

### Example: a Blinkt!

A Blinkt! has 8 APA102 pixels on data GPIO23 (header pin 16) and clock GPIO24 (header pin 18). One frame is 4 zero
bytes, then for each pixel `0xE0 | brightness` (0 to 31), blue, green, red, then 4 bytes of ones. On a Raspberry Pi 5 a Blinkt! showed every frame at 20000 and 40000 Hz but lost some from 60000 Hz up, so the default bit rate is 20000;
if a strip lights only partly or shows wrong colours, lower the bit rate. Three nodes:

1. **Manual** (or any trigger) with the payload: a list of 8 colours, `[[255,0,0],[255,128,0], …]` as `[red, green, blue]`.
2. **JS Function** that builds the frame:

   ```js
   // The APA102 frame for the 8 pixels of a Blinkt!: 4 zero bytes, then for each pixel
   // 0xE0 | brightness (0 to 31), blue, green, red, then 4 bytes of ones.
   const brightness = 7;
   const frame = [0, 0, 0, 0];
   for (const [red, green, blue] of message.payload) {
     frame.push(0xE0 | brightness, blue, green, red);
   }
   frame.push(255, 255, 255, 255);
   message.payload = frame;
   return message;
   ```
3. **Shift Out**: chip service `/dev/gpiochip0`, data line 23, clock line 24, the other settings as they are. Its result,
   `{"sent": 40, "bits": 320, "milliseconds": 3.7, "hertz": 86000}`, replaces the payload (the figures are an example).

## PWM Out

**PWM Out** (`pwm-out`) runs pulse width modulation on a GPIO line: high for the duty's share of each period, low
for the rest. It names a GPIO chip service and a line, like GPIO Out, and holds the line the same way (one node per
line).

| Field | Meaning |
|---|---|
| Chip, Line | the chip service and the line's BCM number |
| Frequency (Hz) | 100 by default; 0.1 to 1000 |
| Duty | `from the Modcron message` (default) or `fixed` |
| Duty path | where the duty is (default `payload`): a number of percent, 0 to 100 |
| Fixed duty (%) | the duty when fixed, from the start |
| Level at stop | `low` (default) or `high` |

- **Done by the plugin, in software:** a thread of its own sets the line. Its timing is the operating system's: on an
  idle Raspberry Pi a level change comes up to about 0.1 ms late, more when the machine is busy. At 1 kHz that is
  about 10 % of a period, so the duty is rough there; at 100 Hz and below it is close. It suits LEDs, fans, buzzers
  and hobby servos (50 Hz), not signals whose timing matters.
- **0 % and 100 %** hold the line low or high, with no thread work. A new duty or frequency starts a new period at
  once.
- **Until the first Modcron message** (duty from the message) the line is low.
- **Hardware PWM later.** The Raspberry Pi's own PWM block (GPIO12, 13, 18, 19) is exact but is driven through
  `/sys/class/pwm`, which a container can only write through a read-write bind of that one PWM chip's folder. Nothing
  of `/sys` is mounted by this plugin's nodes; a later version may offer it as an opt-in.
- **Simulated, it leaves the line alone** and says what it would run.

## Testing

- **Everywhere:** Shift Out runs against a fake chip that records every call to the kernel: the exact levels after each
  call, both bit orders and idle levels, the latch, an APA102 frame for 8 pixels, the rate bound.
  The other nodes run in a real Modcron engine against Pi4J's **mock provider** (`MockBackend` in the tests,
  named by the system property `modcron-test.gpio.backend`, never a server setting): edges, debounce, the claim
  refusal, a chip that goes away and comes back, a burst of 10,000 edges, every level spelling, simulate. The plugin's
  own line requests are tried through the real FFM bindings on any machine against devices that are no GPIO chip.
- **On a Raspberry Pi:** a free line driven as an output and read back, then an edge test with one jumper wire between
  two lines.

## Licence

Apache License 2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE). Copyright 2026 Luumo Factory Limited.

The jar contains Pi4J 4.0.2 (`pi4j-core`, `pi4j-plugin-ffm`; Apache License 2.0) and SLF4J 2.0.17 (MIT), relocated
under `com.modcron.nodes.gpio.shaded`; their licence texts are in [LICENSES/](LICENSES/). Pi4J's mock provider is used
by the tests only and is not in the jar. (Some of Pi4J 4.0.2's source files, in its mock provider and the FFM module's
`module-info.java`, still carry an older LGPL header; the project, its published jars and their poms are Apache-2.0.
Neither file is in this plugin's jar.)
