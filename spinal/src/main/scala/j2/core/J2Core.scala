package j2.core

import spinal.core._
import spinal.lib.misc.plugin._

/** Independently resettable CPU; the reset plugin remains in the enclosing system domain. */
final class J2Core(
    val config: J2CoreConfig,
    pluginFactory: J2CoreConfig => Seq[FiberPlugin]
) extends Component {
  def this(config: J2CoreConfig) = this(config, J2CorePlugins.apply _)
  def this(exposeDebug: Boolean = true) =
    this(J2CoreConfig(exposeDebug = exposeDebug))

  val exposeDebug         = config.exposeDebug
  val io                  = new J2CoreIo(config)
  private val systemClock = ClockDomain.current
  private val coreReset   = Bool()
  val coreClock = systemClock.copy(
    reset  = coreReset,
    config = systemClock.config.copy(resetKind = ASYNC, resetActiveLevel = HIGH)
  )
  val host = coreClock(new PluginHost)
  val plugins = coreClock {
    pluginFactory(config) :+ new J2ExternalPlugin(io, systemClock, coreReset)
  }
  J2CorePlugins.validate(plugins)
  coreClock(host.asHostOf(plugins))
}
