package dawr.core.discovery

import dawr.core.DeviceProvider
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.Path

/** Every device source of v0. The ones that this machine lacks report themselves as not available. */
fun deviceProviders(
    env: Map<String, String> = System.getenv(),
    userHome: Path = Path(System.getProperty("user.home")),
): List<DeviceProvider> {
    val tools = ToolPath(env, userHome)
    val runner = SystemCommandRunner()
    val xcrun = tools.find("xcrun")
    return listOf(
        AdbProvider(tools.find("adb"), tools.find("emulator"), runner),
        SimctlProvider(xcrun, runner, quickRunner = SystemCommandRunner(Duration.ofSeconds(5))),
        DevicectlProvider(xcrun, runner),
    )
}
