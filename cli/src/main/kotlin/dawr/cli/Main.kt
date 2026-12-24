package dawr.cli

import dawr.core.discovery.deviceProviders
import java.time.Clock
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // It runs before every command of an agent, so it skips everything it does not need.
    if (args.contentEquals(arrayOf("guard"))) exitProcess(guard(System.`in`, System.err::println, ::println, System.getenv()))
    val cli = Cli(System.getenv(), Clock.systemDefaultZone(), ::println, System.err::println, deviceProviders())
    exitProcess(cli.run(args.toList()))
}
