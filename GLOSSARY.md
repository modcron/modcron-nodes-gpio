# Glossary

The words the GPIO plugin uses in its code, help texts, errors and docs. Modcron's own words (node, trigger, flow,
service, alarm, simulated, Modcron message) mean what the Modcron Node API says they mean.

## Shared (`com.modcron.nodes.gpio.device`)

**Claim** — A node's hold on something of a device, such as a line: one node per line (or address) and device in a
server. A second node claiming it refuses to start, naming the node that holds it. Let go when the node stops.
_Avoid_: lock, reservation, export.

**Device** — A device file of the machine that a service names: a GPIO chip, an I2C bus, an SPI device, a PWM chip.
Before anything opens it, the plugin checks that the file is there, that it is a device and that the server's user may read and write it, and says what to change if not. _Avoid_: port, interface.

**Native access** — The JVM's permission for code to call native code (here, the system's C library through Java's
Foreign Function & Memory API). The server gives it to the plugins its setting `modcron.plugins.native-access` names;
the server refuses to start the plugin's nodes without it. (A running JVM cannot tell a plugin whether it has it, so
the plugin does not check; a call the JVM refuses is said in words naming the setting.) _Avoid_: JNI (none is used), privileged.

## GPIO (`com.modcron.nodes.gpio`)

**Chip** — A GPIO chip service (`gpio-chip`): a Linux GPIO character device, `/dev/gpiochipN`. On a Raspberry Pi the
40-pin header is `/dev/gpiochip0`. _Avoid_: controller, bank, port.

**Debounce** — How long a new level must hold before GPIO In sends it; a shorter blip is not sent. Done by the plugin,
the same on every chip. _Avoid_: filter, glitch time.

**Edge** — A change of a line's level: rising (low to high) or falling (high to low). GPIO In sends one Modcron message
per edge it is asked for; `initial` marks the level sent at start. _Avoid_: event, interrupt, trigger (a Modcron word).

**Header pin** — A pin's number on the Raspberry Pi's 40-pin header (1 to 40). Only used to help find a line: nodes
name lines, never header pins. _Avoid_: physical pin, board pin.

**Left out** — Edges GPIO In did not send because they came faster than the flow took them: counted, logged and
alarmed, never held. _Avoid_: lost, dropped (alone).

**Level** — A line's state: 1 (high, 3.3 V on a Pi) or 0 (low, 0 V). _Avoid_: value, state (alone), on/off (accepted
as input only).

**Level at stop** — What GPIO Out sets when the node stops: low, high, or leave as it is. Then the line is let go; on a Raspberry
Pi it goes on driving that level until something else sets it.
_Avoid_: shutdown state.

**Line** — One GPIO of a chip, named by its offset on the chip, which on a Raspberry Pi is its BCM number (GPIO17 is
line 17). _Avoid_: pin (alone), port, channel, GPIO number (WiringPi's numbers are different).

**Pull resistor** — The chip's own resistor on an input line, up (to 3.3 V), down (to ground) or none, so it has a
level when nothing drives it. _Avoid_: bias (the kernel's word, in code only), pull-up mode.

## Buses and PWM (`com.modcron.nodes.gpio.i2c`, `.spi`, `.pwm`, `.bus`)

**Address** — An I2C device's 7-bit number on its bus, 0x03 to 0x77, written in hex with 0x or in decimal. Nodes at
one address share the device. _Avoid_: slave address, ID.

**Bytes** — What a bus node sends or gets back, in a Modcron message: an array of numbers 0 to 255, hex text
("1a 80"), or an attachment. _Avoid_: buffer, data (alone), raw.

**Chip select** — The line that picks one SPI device on a bus: C in `/dev/spidevB.C`. One device is wired to each.
_Avoid_: CE, channel (Pi4J's word, in code only), slave select.

**Duty** — The share of each period PWM Out holds its line high, in percent, 0 to 100. _Avoid_: duty cycle (fine in
help), value, level.

**I2C bus** — An I2C bus service (`i2c-bus`): a Linux I2C bus device, `/dev/i2c-N`; bus 1 on a Raspberry Pi's
header. _Avoid_: adapter, port.

**Mode** — An SPI device's clock polarity and phase, 0 to 3, from its data sheet. _Avoid_: SPI type.

**Register** — Where in an I2C device a transfer starts: one or two bytes written first, in the same transfer.
_Avoid_: offset, command (accepted in help only).

**Frame** — The bytes Shift Out clocks out for one Modcron message: 1 to 4096 bytes, taking at most 10 seconds at the
bit rate set. _Avoid_: packet, burst (a Modcron message is the unit that carries it).

**Shift Out** — A node that clocks bytes out bit by bit on a data line and a clock line (and optionally pulses a latch
line), for chips on pins that aren't the SPI pins. _Avoid_: bit-bang node, software SPI (as its name; fine in the help).

**SPI device** — An SPI device service (`spi-device`): a bus and chip select, `/dev/spidevB.C`, with the device's mode
and speed. Two services for one chip select must have the same settings. _Avoid_: SPI bus (for the service), port.

**Software PWM** — PWM done by the plugin's own thread setting a GPIO line, with the operating system's timing (about
0.1 ms late at worst on an idle Pi). The only PWM for now; the Pi's own PWM block comes later. _Avoid_: soft PWM,
bit-banging (in help).

**Transfer** — One exchange with a device on a bus: on I2C a write, a read, or a write then a read with no stop between;
on SPI as many bytes in as out. At most 4096 bytes. _Avoid_: transaction, message (a Modcron word).

**Turn** — A node's go on a bus: nodes on one I2C bus or SPI device make one transfer at a time, in the order they
asked; one that waits more than 5 s is refused in words. _Avoid_: lock, mutex (in code only).
