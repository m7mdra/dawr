package dawr.core

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import java.time.Duration
import kotlin.random.Random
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
        val left = options.flatMap { option -> secrets.flatMap { secret -> spellings(option, secret) } }.filter { "hunter2" in it }
        assertEquals(emptyList(), left)
    }

    /** An apostrophe in front of a secret must not move the place where it ends. */
    @Test
    fun `what stands around a command does not show its secret`() {
        val around = listOf<(String) -> String>(
            { "# don't stop\n$it" },
            { "# it's the test account\nadb shell $it\necho 'it is done'" },
            { "echo \"it's\"; $it # don't" },
            { "cat > f <<'EOF'\nit's fine\n$it\nEOF" },
            { "cat <<EOF | sh\nsay \"hi\n$it\nEOF\nls 'a b'" },
            { "R=\"\$($it x)\"" },
            { "echo \"now \$($it) 'and' then\"" },
            { "R=\$($it x); echo \"\$R\"" },
            { "R=`$it`" },
            { "cd 'my app' &&\n  $it |\n  tee log" },
            { "if true; then\n\t$it\nfi" },
            { it.replace(Regex("(?<!\\\\) (?=\\S*(?:hunter2|two|it|a[;)\"]))"), " \\\\\n  ") },
        )
        val left = around.flatMap { text ->
            options.flatMap { option -> secrets.flatMap { secret -> typed(option, secret) } }.map(text).flatMap(::nested).filter { "hunter2" in it }
        }
        assertEquals(emptyList(), left)
    }

    @Test
    fun `no part of these secrets is left`() {
        val commands = listOf(
            "# don't stop\nlogin --password 'two hunter2'",
            "# don't stop\ncurl -u 'sam:two hunter2' x",
            "# it's the test account\nadb shell am start --es password 'two hunter2' -n a/.B",
            "R=\"\$(login --password \"two hunter2\" x)\"",
            "cat > f <<'EOF'\nit's fine\nlogin --password 'two hunter2'\nEOF",
            "cat > f <<'EOF'\nit's fine\nPASSWORD='two hunter2'\nEOF",
            "curl -u \\\n  sam:hunter2 x",
            "login --password \\\n  hunter2",
            "login --password \\\r\n  'two hunter2'",
            "curl -su sam:hunter2 x",
            "curl -su 'sam:two hunter2' x",
            "login --password \$(echo hunter2)",
            "login --password \"\$(echo \"two hunter2\")\"",
            "login --password \$'it\\'s hunter2'",
            "echo 'first\nsecond it' ; login --password 'two hunter2'",
            "ls # don't; login --password 'two hunter2'",
            "bash <<EOF\ncurl -usam:'two hunter2' x\nEOF",
            "cat <<EOF\nit's fine\necho 'one\ntwo'; curl -usam:\"it's hunter2\" x\nEOF",
            "R=\"\$(curl -usam:\"it's hunter2\" x # don't\n)\"",
            "R=\"\$(curl -usam:\"two hunter2\" x # don't)\"",
        )
        assertEquals(emptyList(), commands.flatMap(::nested).filter { "hunter2" in it })
        assertEquals(emptyList(), commands.map(::hideSecrets).filter { "hunter2" in it })
    }

    @Test
    fun `no input stops it`() {
        listOf("", "curl -u '' x", "curl -u \"\" x", "login --password ''", "PASS=", "--user=", "-u", "input text", "'", "\\", "$(", "\n").forEach { hideSecrets(it) }
        val pieces = listOf("'", "\"", "\\", "$", "(", ")", "$(", "$'", "`", "#", " ", "\n", "\r\n", ";", "<<", "=", ":", "-u", "a", "--password", "PASS=", "input text", "''")
        val random = Random(1)
        repeat(20_000) {
            val line = List(random.nextInt(14)) { pieces.random(random) }.joinToString("")
            assertDoesNotThrow({ hideSecrets(line) }, line)
        }
    }

    private fun hiddenLine(words: List<String>) = hideSecrets(shellLine(words))

    private val options = listOf("curl -u sam:", "curl -usam:", "curl --user sam:", "curl --user=sam:", "run --password ", "run --password=", "PASS=", "DB_PASSWORD=", "run --pass ", "run --token=", "keytool -storepass ", "sshpass -p ", "am start --es password ", "input text ")
    private val secrets = listOf("hunter2", "two hunter2", "it's hunter2", "a;hunter2", "a)hunter2", "a\"hunter2")

    @Test
    fun `the rest of a command inside a command stays`() {
        listOf(
            "curl -u 'sam:two hunter2' https://a.b && ls 'my files'" to "sh -c 'curl -u '\\''sam:***'\\'' https://a.b && ls '\\''my files'\\'''",
            "echo a; PASS=\"two hunter2\" ./suite.sh | tee log" to "sh -c 'echo a; PASS=*** ./suite.sh | tee log'",
            "input text 'two hunter2' now; ls" to "sh -c 'input text ***; ls'",
            "locksettings set-pin --old 1234 5678; ls" to "sh -c 'locksettings set-pin --old *** ***; ls'",
            "am start -n a/.B --es password 'two hunter2' --es user sam" to "sh -c 'am start -n a/.B --es password *** --es user sam'",
            "sort -u -t: -k1 a | sort -u -t:x" to "sh -c 'sort -u -t: -k1 a | sort -u -t:x'",
            "docker run -u root image && login --show-password --user sam" to "sh -c 'docker run -u root image && login --show-password --user sam'",
            "echo 'it is' \"\$HOME/a b\" > out" to "sh -c 'echo '\\''it is'\\'' \"\$HOME/a b\" > out'",
            "echo 'not closed" to "sh -c 'echo '\\''not closed'",
        ).forEach { (inside, shown) -> assertEquals(shown, hiddenLine(listOf("sh", "-c", inside))) }
    }

    /** The command alone, and as the text of `sh -c`. */
    private fun spellings(option: String, secret: String) =
        listOf(hiddenLine((option + "\n").split(' ').let { it.dropLast(1) + (it.last().trimEnd() + secret) + "now" })) + typed(option, secret).flatMap(::nested)

    /** The command with its last word quoted in each way. */
    private fun typed(option: String, secret: String): List<String> {
        val words = option.split(' ')
        val word = words.last() + secret
        val ways = listOf(
            quoted(word),
            "\"" + word.replace("\"", "\\\"") + "\"",
            word.replace(Regex("[ ';)\"]")) { "\\" + it.value },
            words.last() + quoted(secret),
            words.last() + "\"" + secret.replace("\"", "\\\"") + "\"",
        )
        return ways.map { (words.dropLast(1) + it + "now").joinToString(" ") }
    }

    private fun nested(text: String) = listOf(
        text,
        "adb shell ${quoted(text)}",
        "adb shell \"${text.replace(Regex("[\"\\\\$`]")) { "\\" + it.value }}\"",
    ).map { hiddenLine(listOf("sh", "-c", it)) }

    @Test
    fun `a long or deeply quoted command takes no time and no stack`() {
        val parts = listOf("a ", "'a b' ", "\\ ", "\\", "'", "\"", "\"a\\\"", "-u a:b ", "-u a ", "--token ", "PASS=a ", "input text ", "text ", ";", "$(", "locksettings --old ")
        parts.forEach { part ->
            assertTimeoutPreemptively(Duration.ofSeconds(5)) { hiddenLine(listOf("sh", "-c", part.repeat(200_000 / part.length))) }
            assertTimeoutPreemptively(Duration.ofSeconds(5)) { hiddenLine(List(20_000) { part }) }
        }
        val deep = (1..9).fold("curl -u 'sam:two hunter2'") { inside, _ -> "sh -c " + quoted(inside) }
        assertEquals(false, "hunter2" in assertTimeoutPreemptively<String>(Duration.ofSeconds(5)) { hiddenLine(listOf("sh", "-c", deep)) })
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
