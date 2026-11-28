package j2.bus

import spinal.core._
import spinal.lib._
import spinal.lib.misc.Plru
import scala.language.postfixOps

case class J2ReadCacheConfig(
    cacheBytes: Int = 4096,
    lineBytes: Int = 32,
    baseAddress: BigInt = 0,
    rangeBytes: BigInt = BigInt(1) << 32,
    ways: Int = 2
) {
  require(isPow2(lineBytes) && lineBytes >= 8, "line size must be a power of two, at least 8 bytes")
  require(ways > 0 && isPow2(ways), "way count must be a positive power of two")
  require(
    isPow2(cacheBytes) && cacheBytes.toLong >= 2L * ways * lineBytes,
    "capacity must be a power of two with at least two sets"
  )
  require(
    baseAddress >= 0 && rangeBytes > 0 && baseAddress + rangeBytes <= (BigInt(1) << 32),
    "cache window must fit in the 32-bit address space"
  )
  require(
    baseAddress % lineBytes == 0 && rangeBytes % lineBytes == 0,
    "cache window boundaries must be line aligned"
  )
  val sets: Int          = cacheBytes / lineBytes / ways
  val endAddress: BigInt = baseAddress + rangeBytes // exclusive; may equal 2^32
}

object J2ReadCacheConfig {
  val default: J2ReadCacheConfig = J2ReadCacheConfig()
}

/** Blocking, read-only, set-associative cache with a target-independent word-burst refill port. A
  * line is published only after its complete refill. Accepted commands are irrevocable; the
  * response remains valid until consumed.
  */
final class J2ReadCacheEngine(val config: J2ReadCacheConfig = J2ReadCacheConfig())
    extends Component {
  private val ways         = config.ways
  private val lineBytes    = config.lineBytes
  private val sets         = config.sets
  private val offsetBits   = log2Up(lineBytes)
  private val wordsPerLine = lineBytes / 4
  private val wordBits     = log2Up(wordsPerLine)
  private val setBits      = log2Up(sets)
  private val tagBits      = 32 - offsetBits - setBits
  val io: Io               = new Io
  class Io extends Bundle {
    val bus: J2MemoryPort   = slave(J2MemoryPort())
    val refill: J2ReadBurst = master(J2ReadBurst(wordBits))
    val invalidate: Bool    = in Bool ()
    val hold: Bool          = in Bool ()
    val busy: Bool          = out Bool ()
  }

  private object State extends SpinalEnum {
    val IDLE: E     = newElement()
    val LOOKUP: E   = newElement()
    val COMMAND: E  = newElement()
    val REFILL: E   = newElement()
    val RESPONSE: E = newElement()
    val ERROR: E    = newElement()
  }
  private val state       = RegInit(State.IDLE)
  private val address     = Reg(UInt(32 bits)) init 0
  private val invalidated = RegInit(False)
  private val victim      = if (ways == 1) U(0, 1 bits) else Reg(UInt(log2Up(ways) bits)) init 0
  private val wordIndex   = Reg(UInt(wordBits bits)) init 0
  private val overflow    = RegInit(False)
  private val refillError = RegInit(False)
  private val result      = Reg(Bits(32 bits)) init 0
  private val valid       = Vector.fill(ways)(Vec.fill(sets)(RegInit(False)))
  private val tags        = Vector.fill(ways)(Mem(UInt(tagBits bits), sets))
  private val words       = Vector.fill(ways)(Mem(Bits(32 bits), sets * wordsPerLine))
  private val invalidate  = io.invalidate
  // Use 33 bits so the exclusive upper bound 2^32 cannot wrap to zero.
  private val inRange = io.bus.cmd.address.resize(33) >= U(config.baseAddress, 33 bits) &&
    io.bus.cmd.address.resize(33) < U(config.endAddress, 33 bits)
  io.bus.cmd.ready := state === State.IDLE && !io.hold && !invalidate
  private val accept = io.bus.cmd.fire
  private val set    = address(offsetBits + setBits - 1 downto offsetBits)
  private val tag    = address(31 downto offsetBits + setBits)
  private val readTags =
    tags.map(_.readSync(io.bus.cmd.address(offsetBits + setBits - 1 downto offsetBits), accept))
  private val readWords =
    words.map(_.readSync(io.bus.cmd.address(offsetBits + setBits - 1 downto 2), accept))
  private val validWays = Vec(valid.map(_(set))).asBits
  private val hits      = Vec(readTags.indices.map(i => validWays(i) && readTags(i) === tag)).asBits
  private val hit       = hits.orR && !invalidated
  private val lookup    = state === State.LOOKUP && !invalidate
  private val complete  = state === State.REFILL && io.refill.rsp.fire && io.refill.rsp.last
  private val goodFill =
    complete && wordIndex === wordsPerLine - 1 && !overflow && !refillError && !io.refill.rsp.fragment.error &&
      !invalidated && !invalidate

  // Prefer an empty way. A full set uses tree pseudo-LRU (exact LRU for two ways).
  private val chosen =
    if (ways == 1) victim
    else {
      val plru    = Plru(ways, withEntriesValid = false)
      val history = Vec.fill(sets)(Reg(Bits((ways - 1) bits)) init 0)
      plru.io.context.state.assignFromBits(history(set))
      plru.io.update.id := Mux(goodFill, victim, OHToUInt(hits))
      when((lookup && hit) || goodFill)(history(set) := plru.io.update.state.asBits)
      val next = Mux(validWays.andR, plru.io.evict.id, OHToUInt(OHMasking.first(~validWays)))
      when(lookup && !hit)(victim                    := next)
      next
    }

  io.busy               := state =/= State.IDLE
  io.bus.rsp.valid      := (state === State.RESPONSE && !invalidate) || state === State.ERROR
  io.bus.rsp.error      := state === State.ERROR
  io.bus.rsp.data       := result
  io.refill.cmd.valid   := state === State.COMMAND
  io.refill.cmd.address := (address(31 downto offsetBits) ## U(0, offsetBits bits)).asUInt
  io.refill.cmd.length  := wordsPerLine - 1
  io.refill.rsp.ready   := state === State.REFILL

  for (way <- 0 until ways) {
    when(lookup && !hit && chosen === way)(valid(way)(set) := False)
    when(goodFill && victim === way)(valid(way)(set)       := True)
    words(way).write(
      address = (set ## wordIndex).asUInt,
      data    = io.refill.rsp.fragment.data,
      enable = state === State.REFILL && io.refill.rsp.fire &&
        !overflow && victim === way
    )
    tags(way).write(set, tag, goodFill && victim === way)
  }

  switch(state) {
    is(State.IDLE) {
      when(accept) {
        address     := (io.bus.cmd.address(31 downto 2) ## U(0, 2 bits)).asUInt
        invalidated := False
        state       := Mux(io.bus.cmd.write || !inRange, State.ERROR, State.LOOKUP)
      }
    }
    is(State.LOOKUP) {
      when(!invalidate) {
        when(hit) {
          result := (if (ways == 1) readWords.head else MuxOH(hits, readWords))
          state  := State.RESPONSE
        } otherwise {
          invalidated := False
          wordIndex   := 0
          overflow    := False
          refillError := False
          state       := State.COMMAND
        }
      }
    }
    is(State.COMMAND) {
      // Backends may start consuming a command before asserting ready.
      // Keep the command stable until it is accepted, then drain the full response.
      when(io.refill.cmd.fire)(state := State.REFILL)
    }
    is(State.REFILL) {
      when(io.refill.rsp.fire) {
        when(io.refill.rsp.fragment.error)(refillError := True)
        when(wordIndex === address(offsetBits - 1 downto 2)) {
          result := io.refill.rsp.fragment.data
        }
        when(wordIndex === wordsPerLine - 1)(overflow := True) otherwise {
          wordIndex := wordIndex + 1
        }
        when(io.refill.rsp.last) {
          when(
            wordIndex =/= wordsPerLine - 1 || overflow || refillError || io.refill.rsp.fragment.error
          )(state := State.ERROR)
            .elsewhen(invalidated || invalidate)(state := State.LOOKUP)
            .otherwise(state := State.RESPONSE)
        }
      }
    }
    is(State.RESPONSE) {
      when(invalidate)(state := State.LOOKUP)
        .elsewhen(io.bus.rsp.fire)(state := State.IDLE)
    }
    is(State.ERROR)(when(io.bus.rsp.fire)(state := State.IDLE))
  }

  // Invalidation wins over line publication, including the final refill word.
  when(invalidate) {
    for (way <- valid; entry <- way) entry := False
    invalidated                            := True
  }
}
