package dawr.desk

import dawr.core.LoginItem

/** One line of the options. [choose] does it. */
class Option(val text: String, val enabled: Boolean, val choose: () -> Unit)

/**
 * What an installed app can set up on this machine. Null stands for an app that is not installed. [say] tells the person
 * what happened. [hand] gets a command that the person has to run, and answers where they find it.
 */
fun options(loginItem: LoginItem?, commandLink: CommandLink?, updates: Updates, hand: (String) -> String, say: (String) -> Unit): List<Option> {
    fun option(text: String, enabled: Boolean, choose: () -> Unit) = Option(if (enabled) text else "$text (installed app only)", enabled) {
        runCatching(choose).onFailure { say("That did not work: ${it.message}") }
    }
    val atLogin = loginItem?.isEnabled() ?: false
    val looks = updates.isEnabled()
    return listOf(
        option(if (atLogin) "Do not open at login" else "Open at login", loginItem != null) { loginItem?.setEnabled(!atLogin) },
        option("Install the dawr command", commandLink != null) { commandLink?.install()?.let { say(it.message(hand)) } },
        option(if (looks) "Do not look for updates" else "Look for updates", enabled = true) { updates.setEnabled(!looks) },
    )
}

private fun CommandLink.Result.message(hand: (String) -> String) = when (this) {
    is CommandLink.Result.Installed -> "dawr is in ${link.parent}. Agents and new terminals can use it."
    is CommandLink.Result.InTheWay -> "$link is a file that Dawr did not make. Remove it first."
    is CommandLink.Result.NeedsAdmin -> "Dawr may not write to that folder. The command for your terminal is ${hand(command)}."
}
