package dawr.core

import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class HideSecretsTest {
    /** A blocked command is hidden twice: by itself, and in the sentence about it. */
    private fun check(vararg lines: Pair<String, String>) = lines.forEach { (line, shown) ->
        assertEquals(shown, hideSecrets(line))
        assertEquals("No lease for `$shown`, in shop-app", hideSecrets("No lease for `$shown`, in shop-app"))
    }

    @Test
    fun `the value of a secret name is hidden`() = check(
        "login --password hunter2 --user sam" to "login --password *** --user sam",
        "login --password=hunter2 --user sam" to "login --password=*** --user sam",
        "login --password 'my \"long\" one' next" to "login --password *** next",
        "API_KEY=abc123 ./suite.sh" to "API_KEY=*** ./suite.sh",
        "./gradlew connectedCheck -Ptest.user.passwd=x -PapiToken=y" to "./gradlew connectedCheck -Ptest.user.passwd=*** -PapiToken=***",
        "am instrument -w -e userPassword hunter2 -e class a.B x/y" to "am instrument -w -e userPassword *** -e class a.B x/y",
        "am start --es auth_token abc -n a/.B" to "am start --es auth_token *** -n a/.B",
        """curl -d '{"password": "hunter2", "user": "sam"}'""" to """curl -d '{"password": ***, "user": "sam"}'""",
        "curl 'http://a.b/c?token=abc&page=2'" to "curl 'http://a.b/c?token=***'",
        "x '--password=a b&c' y" to "x '--password=***' y",
        """x --password 'it'\''s me' y""" to "x --password *** y",
        """curl -d "{\"password\": \"hunter2\"}"""" to """curl -d "{\"password\": ***}"""",
        """sh -c 'login --password '\''a b'\'' --user sam'""" to "sh -c 'login --password *** --user sam'",
        "TEST_PIN=1234 ./suite.sh --pin 1234 --spinner on" to "TEST_PIN=*** ./suite.sh --pin *** --spinner on",
        """sh -c 'login --password my\ hunter2 --user sam'""" to "sh -c 'login --password *** --user sam'",
        "DB_PASS=hunter2 ./suite.sh --pass hunter2" to "DB_PASS=*** ./suite.sh --pass ***",
        "keytool -list -storepass hunter2 -keystore a.jks" to "keytool -list -storepass *** -keystore a.jks",
        "curl -u 'sam:two hunter2' https://a.b" to "curl -u 'sam:***' https://a.b",
        "curl '--user=sam:two hunter2' https://a.b" to "curl '--user=sam:***' https://a.b",
        "curl -u 'sam:it'\\''s hunter2' https://a.b" to "curl -u 'sam:***' https://a.b",
        """sh -c 'curl -u "sam:two hunter2" https://a.b'""" to """sh -c 'curl -u "sam:***" https://a.b'""",
        "env 'DB_PASS=two hunter2' ./suite.sh" to "env 'DB_PASS=***' ./suite.sh",
        "sh -c 'PASS=\"two hunter2\" ./suite.sh'" to "sh -c 'PASS=***'",
        "run '--db-pass=two hunter2' now" to "run '--db-pass=***' now",
        "curl -u sam:hunter2 https://a.b" to "curl -u sam:*** https://a.b",
        "login --password=a}b --user sam" to "login --password=*** --user sam",
        "sshpass -p hunter2 ssh a" to "sshpass -p *** ssh a",
        "adb shell locksettings set-pin 1234" to "adb shell locksettings set-pin ***",
        "adb shell locksettings set-pin --old 1234 5678" to "adb shell locksettings set-pin --old *** ***",
        "adb shell locksettings clear --old 1234" to "adb shell locksettings clear --old ***",
        "maestro test -e PASSCODE=1234 login.yaml" to "maestro test -e PASSCODE=*** login.yaml",
    )

    @Test
    fun `typed text is hidden`() = check(
        "adb shell input text hunter2" to "adb shell input text ***",
        "adb shell input keyboard text 'hunter2'" to "adb shell input keyboard text ***",
        "adb shell \"input text hunter2 && input keyevent 66\"" to "adb shell \"input text *** && input keyevent 66\"",
        """adb shell 'input text my\ secret\;1 && ls'""" to "adb shell 'input text *** && ls'",
        "adb shell input text my secret; ls" to "adb shell input text ***; ls",
        """adb shell 'input text '\''two words'\'' && ls'""" to "adb shell 'input text *** && ls'",
        """adb shell 'input text "two words"'""" to "adb shell 'input text ***'",
    )

    @Test
    fun `logins and known tokens are hidden wherever they are`() = check(
        "curl https://sam:hunter2@a.b/c" to "curl https://***@a.b/c",
        "curl -H 'Authorization: Bearer abc.def-123'" to "curl -H 'Authorization: ***'",
        "x Bearer abcdef123456" to "x Bearer ***",
        "x ghp_abcdefghijklmnop1234 y" to "x *** y",
        "x eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abc y" to "x *** y",
        "dawr renew 7-k3f9x2mq" to "dawr renew 7-***",
    )

    @Test
    fun `ordinary commands stay readable`() = listOf(
        "./gradlew :auth:connectedDebugAndroidTest --tests com.a.TokenTest",
        "am instrument -w -e class com.a.PasswordScreenTest,com.a.TokenTest com.a.test/androidx.test.runner.AndroidJUnitRunner",
        "adb shell pm grant com.a android.permission.CAMERA",
        "maestro test flows/reset-password.yaml flows/login.yaml",
        "login --show-password --user sam",
        "adb shell dumpsys input",
        "adb install /tmp/a@b/app.apk",
        "cat tokens.txt secrets/list",
        "a basic check of everything",
        "suite 3 of 12, pass: 40, fail: 2",
        "docker run -u root image",
        "adb shell locksettings get-disabled",
        "./gradlew :core:secrets:connectedDebugAndroidTest",
    ).forEach { assertEquals(it, hideSecrets(it)) }

    @Test
    fun `no way to quote a secret keeps a part of it`() {
        val options = listOf("curl -u sam:", "curl -usam:", "curl --user sam:", "curl --user=sam:", "run --password ", "run --password=", "PASS=", "DB_PASSWORD=", "run --pass ", "run --token=", "keytool -storepass ", "sshpass -p ", "am start --es password ", "input text ")
        val secrets = listOf("hunter2", "two hunter2", "it's hunter2", "a;hunter2", "a)hunter2", "a\"hunter2")
        val left = options.flatMap { option -> secrets.flatMap { secret -> spellings(option, secret) } }.filter { "hunter2" in it }
        assertEquals(emptyList(), left)
    }

    @Test
    fun `the rest of a command inside a command stays`() {
        listOf(
            "curl -u 'sam:two hunter2' https://a.b && ls 'my files'" to "sh -c 'curl -u sam:*** https://a.b && ls '\\''my files'\\'''",
            "echo a; PASS=\"two hunter2\" ./suite.sh | tee log" to "sh -c 'echo a; PASS=*** ./suite.sh | tee log'",
            "input text 'two hunter2' now; ls" to "sh -c 'input text ***; ls'",
            "locksettings set-pin --old 1234 5678; ls" to "sh -c 'locksettings set-pin --old *** ***; ls'",
            "am start -n a/.B --es password 'two hunter2' --es user sam" to "sh -c 'am start -n a/.B --es password *** --es user sam'",
            "sort -u -t: -k1 a | sort -u -t:x" to "sh -c 'sort -u -t: -k1 a | sort -u -t:x'",
            "docker run -u root image && login --show-password --user sam" to "sh -c 'docker run -u root image && login --show-password --user sam'",
            "echo 'it is' \"\$HOME/a b\" > out" to "sh -c 'echo '\\''it is'\\'' \"\$HOME/a b\" > out'",
            "echo 'not closed" to "sh -c 'echo '\\''not closed'",
        ).forEach { (inside, shown) -> assertEquals(shown, shownLine(listOf("sh", "-c", inside))) }
    }

    /** The command with its last word quoted in each way, alone as the text of `sh -c`, and one level deeper. */
    private fun spellings(option: String, secret: String): List<String> {
        val words = option.split(' ')
        val word = words.last() + secret
        val typed = listOf(
            quoted(word),
            "\"" + word.replace("\"", "\\\"") + "\"",
            word.replace(Regex("[ ';)\"]")) { "\\" + it.value },
            words.last() + quoted(secret),
            words.last() + "\"" + secret.replace("\"", "\\\"") + "\"",
        )
        val before = words.dropLast(1)
        val inside = typed.map { (before + it + "now").joinToString(" ") }
        return listOf(shownLine(before + word + "now")) + inside.map { shownLine(listOf("sh", "-c", it)) } +
            inside.map { shownLine(listOf("sh", "-c", "adb shell ${quoted(it)}")) } +
            inside.map { shownLine(listOf("sh", "-c", "adb shell \"${it.replace(Regex("[\"\\\\]")) { match -> "\\" + match.value }}\"")) }
    }

    @Test
    fun `a long or deeply quoted command takes no time and no stack`() {
        val parts = listOf("a ", "'a b' ", "\\ ", "\\", "'", "\"", "\"a\\\"", "-u a:b ", "-u a ", "--token ", "PASS=a ", "input text ", "text ", ";", "$(", "locksettings --old ")
        parts.forEach { part ->
            assertTimeoutPreemptively(Duration.ofSeconds(5)) { shownLine(listOf("sh", "-c", part.repeat(200_000 / part.length))) }
            assertTimeoutPreemptively(Duration.ofSeconds(5)) { shownLine(List(20_000) { part }) }
        }
        val deep = (1..9).fold("curl -u 'sam:two hunter2'") { inside, _ -> "sh -c " + quoted(inside) }
        assertEquals(false, "hunter2" in assertTimeoutPreemptively<String>(Duration.ofSeconds(5)) { shownLine(listOf("sh", "-c", deep)) })
    }

    @Test
    fun `a very long line takes no time and no stack`() {
        val hard = listOf("a", "token", "--a-", "\\\"", "'\\''", "\"password\": \"\\", "input text ", "-e ", "x ", "://a:", "-u a", "-u 'a:", "-u \"a:", "'--user=a:", "'A_PASS=", "'--a-pass=", "'\\''", "A_PASS", "--a-pass ", "\\ ", "token=\\a", "input text \\a ", "locksettings a --old ")
        hard.forEach { part ->
            val line = part.repeat(200_000 / part.length)
            assertTimeoutPreemptively(Duration.ofSeconds(5)) { hideSecrets(line) }
        }
    }
}
