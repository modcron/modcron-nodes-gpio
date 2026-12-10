# 0002 A node refuses to start only for a mistake waiting does not mend

**Status:** Accepted (December 2026)

**Context:** A refused start is a crash: a trigger is restarted three times and then hard failed, a processing node at
once. A GPIO chip can be missing for a while (a board still booting, an expander not plugged in, a container started
before the device was passed in) and come back.

**Decision:** A node refuses to start for a line another node of the server holds, a chip service that names no GPIO
chip. (Native access is refused by the server itself, by its setting, before a node starts.) When the chip is not there, may not be opened, or
another program holds the line, the node starts, raises its alarm with the words, and tries again (GPIO In every few
seconds, then once a minute; GPIO Out with each Modcron message, which goes to the error output meanwhile). Rejected:
refusing to start for everything (a flow deployed before the device is there would need a reset by hand).

**Consequences:** A wrong device name shows as an alarm that does not clear, not as a hard failed node.
