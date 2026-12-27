package dawr.desk

import dawr.core.LoginItem
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.isExecutable
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Starts the app without its window. */
const val BACKGROUND = "--background"

/** Each system starts what a file in a certain folder names. An app that has moved counts as not enabled. */
class FileLoginItem(private val file: Path, private val text: String) : LoginItem {
    override fun isEnabled() = runCatching(file::readText).getOrNull() == text

    override fun setEnabled(enabled: Boolean) {
        if (enabled) file.createParentDirectories().writeText(text) else file.deleteIfExists()
    }
}

/** The program of the app that this process belongs to, or null. The `dawr` command of an installed app runs on the [runtime] of the app. */
fun installedApp(runtime: Path = Path(System.getProperty("java.home"))): String? = System.getProperty("jpackage.app-path")
    ?: listOf("../../../MacOS/Dawr", "../../bin/Dawr").map { runtime.resolve(it).normalize() }.firstOrNull { it.isExecutable() }?.toString()

/** Null when this process is not an installed [app], or one that goes away, because then there is nothing to start. */
fun loginItem(
    app: String? = installedApp(),
    system: String = System.getProperty("os.name"),
    env: Map<String, String> = System.getenv(),
    userHome: Path = Path(System.getProperty("user.home")),
): LoginItem? = when {
    app == null || goesAway(app) -> null
    system.startsWith("Mac") -> FileLoginItem(userHome.resolve("Library/LaunchAgents/$APP_ID.plist"), launchAgent(app.substringBeforeLast("/Contents/MacOS/")))
    system.startsWith("Windows") -> env["APPDATA"]?.let {
        FileLoginItem(Path(it).resolve("Microsoft/Windows/Start Menu/Programs/Startup/Dawr.cmd"), "@chcp 65001 >nul\r\n@start \"\" \"${app.replace("%", "%%")}\" $BACKGROUND\r\n")
    }
    else -> FileLoginItem((env["XDG_CONFIG_HOME"]?.takeIf(String::isNotBlank)?.let(::Path) ?: userHome.resolve(".config")).resolve("autostart/$APP_ID.desktop"), autostart(app))
}

private const val APP_ID = "io.github.m7mdra.dawr"

/** A program that launchd starts itself takes the keyboard focus. `open -g` leaves the app in front where it is. */
private fun launchAgent(bundle: String) = """
    <?xml version="1.0" encoding="UTF-8"?>
    <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
    <plist version="1.0">
    <dict>
        <key>Label</key>
        <string>$APP_ID</string>
        <key>ProgramArguments</key>
        <array>
            <string>/usr/bin/open</string>
            <string>-g</string>
            <string>-a</string>
            <string>${bundle.replace("&", "&amp;").replace("<", "&lt;")}</string>
            <string>--args</string>
            <string>$BACKGROUND</string>
        </array>
        <key>RunAtLoad</key>
        <true/>
    </dict>
    </plist>
""".trimIndent() + "\n"

private fun autostart(app: String) = """
    [Desktop Entry]
    Type=Application
    Name=Dawr
    Exec="${app.replace(Regex("""["`$\\]"""), """\\\\$0""").replace("%", "%%")}" $BACKGROUND
""".trimIndent() + "\n"
