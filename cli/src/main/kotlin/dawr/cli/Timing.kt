package dawr.cli

import java.time.Duration

/** How often the commands that wait do something. Tests use shorter times. */
class Timing(
    val pause: Duration = Duration.ofSeconds(1),
    val firstLooksEvery: Duration = Duration.ofSeconds(10),
    val othersLookEvery: Duration = Duration.ofSeconds(60),
    val lookPatience: Duration = Duration.ofSeconds(60),
)
