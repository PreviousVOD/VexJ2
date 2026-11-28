# Reusable read cache

[SoC reference](soc.md#spi-xip-and-read-cache) · [Native AHB memory paths](ahb-memory.md)

`J2ReadCache` combines an AHB5 endpoint, APB4 control and `J2ReadCacheEngine`.
The engine is a blocking, read-only, set-associative cache with a generic word-burst
refill port. `J2CachedSpiFlash` connects it to SPI; the engine itself does not
know the flash protocol or physical offset.

## Geometry

Set `xipCacheBytes` (total data capacity), `xipCacheLineBytes`, and `xipCacheWays` in
`J2SocConfig` or the board's `board.properties`. Wukong V1 uses 8 KiB and four
ways. Tang Primer and Wukong Quad use the SoC defaults of 4 KiB and two ways.
All three have 32-byte lines and 64 sets. The number of sets is
`xipCacheBytes / (xipCacheLineBytes * xipCacheWays)`.
Each setting must be a positive power of two, with at least eight bytes per line
and at least two sets. The XIP base, window size and physical flash offset must
be line aligned. The standalone `J2ReadCacheConfig` uses `cacheBytes`,
`lineBytes` and `ways` for the same geometry.

Tag and data arrays use synchronous reads. Valid bits reset independently of
the RAM contents. One way gives a direct-mapped cache. Associative caches fill
an invalid way first. Full sets use exact LRU with two ways and tree pseudo-LRU
with four or more ways. Instruction and data reads
share the same cache through the upstream XIP arbiter.

## Transactions and invalidation

The engine retains each accepted command until completion. Writes and reads
outside its configured window return errors. A hit returns the requested word;
a miss issues one aligned full-line burst. It publishes the line only after
all words arrive without error. Short, long or errored refills return errors
and do not publish a partial line. There is no early restart or prefetch.

Invalidation clears all valid bits and wins over concurrent publication.
An in-flight refill drains before retry; invalidation before response delivery
also forces a retry. `hold` stops new admissions without cancelling an already
accepted request. The SPI wrapper uses this to serialize control transactions
with refills and physical CS release. Successful nonempty flash-control writes
invalidate the cache automatically.

The APB control register at local offset zero reads busy in bit 1. Writing
bit 0 with PSTRB[0] set invalidates all lines; other offsets report PSLVERR.
Its SoC address is `xipCacheControlBase` in the board profile (currently
`0x40004000`). On SH-2 BE32, the low byte is at base+3. Invalidation is not a
writeback operation: this cache never holds dirty data.

## Validation

`J2AhbReadCacheSpec` covers AHB ownership, legal access lanes, refill failures,
waits, invalidation and command retention. `J2ReadCacheSpec` retains reference
fixture coverage across multiple capacities and line sizes, including LRU and
refill cancellation at its legacy adapter boundary. SPI and SoC tests cover
control/refill serialization and XIP execution. Benchmark comparisons belong
in [CoreMark](coremark.md); simulator throughput and FPGA clock frequency are
separate measurements.
