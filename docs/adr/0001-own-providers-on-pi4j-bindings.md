# 0001 The plugin drives devices with its own Pi4J providers, on Pi4J's FFM bindings

**Status:** Accepted (December 2026)

**Context:** Pi4J 4's FFM providers check access by *names* before they open anything: the user must be in a group
called `gpio` (or `dialout`, `i2c`, `spi`) looked up by user name, and the device's group must have that name. In a
container (a numeric user with no passwd entry, the device's group added by number) both checks fail, though the kernel
would allow the access. The GPIO input provider also loses the device silently when it goes away, puts its debounce on
the wrong line, and requests an output low before setting its initial level.

**Decision:** Keep Pi4J's I/O model (contexts, digital inputs and outputs) and its FFM bindings to the kernel
(`ioctl`, `poll`, the GPIO v2 structures), and write the providers in the plugin. The kernel decides access; the
plugin's one check (`DeviceAccess`) and the kernel's error numbers (`Errno`) give the words. Debounce is done by the
plugin. Rejected: Pi4J's FFM providers (refused in every container); patching or forking them (more code we do not own);
JNI or a bundled native library (none is needed).

**Consequences:** About 300 lines of provider code to keep, tested on a Raspberry Pi. The tests drive the nodes through
Pi4J's mock providers, so the node code is the same on both. Pi4J's provider fixes are not picked up automatically.
