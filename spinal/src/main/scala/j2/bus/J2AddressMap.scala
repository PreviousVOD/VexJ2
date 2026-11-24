package j2.bus

import spinal.lib.bus.misc.SizeMapping

/** Architectural device apertures; board profiles assign leaves within external IP space. */
object J2AddressMap {
  val externalIp: SizeMapping = SizeMapping(0x40000000L, 0x10000000L)
  val ppb: SizeMapping        = SizeMapping(0xe0000000L, 0x10000000L)
  val pioBase: BigInt         = externalIp.base

  def externalIpContains(base: BigInt, size: BigInt): Boolean =
    base >= externalIp.base && size > 0 && base + size <= externalIp.base + externalIp.size
}
