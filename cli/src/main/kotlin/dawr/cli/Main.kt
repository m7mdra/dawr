package dawr.cli

import dawr.core.discovery.deviceProviders
import java.time.Clock
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.system.exitProcess

private val driverLog = Logger.getLogger("org.sqlite")

fun main(args: Array<String>) {
    // The driver logs stack traces that the one-line error already covers.
    driverLog.level = Level.OFF
    val cli = Cli(System.getenv(), Clock.systemDefaultZone(), ::println, System.err::println, deviceProviders())
    exitProcess(cli.run(args.toList()))
}
