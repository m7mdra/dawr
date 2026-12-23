package dawr.core.discovery

import java.time.Duration

/** What runs on an Android device, from the answer to [QUESTION]. */
internal class AndroidProcesses private constructor(private val processes: List<Process>, private val tests: List<Test>) {
    private class Process(val pid: Long, val parent: Long, val user: String, val age: Duration, val name: String)

    /** An instrumentation test runs in the app that it tests, so it goes on when the shell that started it is gone. */
    private class Test(val app: String, val pids: Set<Long>)

    /** The names and the shell command that ends them. */
    class Leftovers(val names: List<String>, val command: String)

    /** What `adb shell` started within the last [age]. */
    fun startedWithin(age: Duration): Leftovers? {
        val young = processes.filter { it.age <= age + ROUNDED_UP }
        val left = young.filter { it.user == "shell" && it.name !in system }
        val apps = tests.filter { test -> young.any { it.pid in test.pids } }.map { it.app }.distinct()
        if (left.isEmpty() && apps.isEmpty()) return null
        val kill = if (left.isEmpty()) "" else "kill -9 ${left.joinToString(" ") { "${it.pid}" }}; "
        return Leftovers((left.map { it.name } + apps).distinct(), kill + apps.joinToString("") { "am force-stop $it; " } + "true")
    }

    companion object {
        /** `ps` subtracts whole seconds, so an age can be this much too high. */
        private val ROUNDED_UP = Duration.ofSeconds(1)

        const val QUESTION = "echo $$; ps -A -o PID,PPID,USER,ETIME,NAME; dumpsys activity processes | grep -A 20 'Instrumentation #'; true"

        /** The shell user also runs these parts of Android. `adbd` starts `abb` for the first install and keeps it. */
        private val system = setOf("adbd", "abb", "com.android.shell")
        private val process = Regex("(\\d+)\\s+(\\d+)\\s+(\\S+)\\s+(?:(\\d+)-)?(?:(\\d+):)?(\\d+):(\\d+)\\s+(.+)")
        private val testProcess = Regex("ProcessRecord\\{\\S+ (\\d+):")
        private val testedApp = Regex("mTargetInfo=ApplicationInfo\\{\\S+ ([A-Za-z0-9._]+)\\}")

        fun parse(answer: String): AndroidProcesses {
            val lines = answer.lines().map { it.trim() }
            if (lines.none { it.startsWith("PID ") }) throw ToolFailedException("it does not list its processes")
            val own = lines.first().toLongOrNull()
            val processes = lines.mapNotNull(process::matchEntire).map { match ->
                val (pid, parent, user, days, hours, minutes, seconds, name) = match.destructured
                val age = Duration.ofDays(days.toLongOrNull() ?: 0).plusHours(hours.toLongOrNull() ?: 0).plusMinutes(minutes.toLong()).plusSeconds(seconds.toLong())
                Process(pid.toLong(), parent.toLong(), user, age, name)
            }.filter { it.pid != own && it.parent != own }
            return AndroidProcesses(processes, tests(lines))
        }

        private fun tests(lines: List<String>): List<Test> {
            val starts = lines.indices.filter { lines[it].startsWith("Instrumentation #") }
            return starts.mapIndexedNotNull { index, start ->
                val block = lines.subList(start, starts.getOrElse(index + 1) { lines.size })
                val pids = block.mapNotNull { testProcess.find(it)?.groupValues?.get(1)?.toLong() }
                block.firstNotNullOfOrNull(testedApp::find)?.let { Test(it.groupValues[1], pids.toSet()) }
            }
        }
    }
}
