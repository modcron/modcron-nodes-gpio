# 0003 Edges that come faster than the flow takes them are left out, not held

**Status:** Accepted (December 2026)

**Context:** A line can change thousands of times a second (a fast signal, a noisy wire). Each edge would be a Modcron
message; holding every one until the flow takes it would grow the heap without bound and hold up the chip's watcher.

**Decision:** Edges wait in a queue of 1,024; past it the newest are left out and counted. The node logs how many and
raises its alarm, cleared after half a minute without one. An edge whose level is the one last seen is not sent, so after
a burst no edge is sent twice in a row. Rejected: holding them (memory), sampling (hides the edges that did come).

**Consequences:** A flow that needs every edge of a fast signal needs a counter, not GPIO In (a later version may
count edges).
