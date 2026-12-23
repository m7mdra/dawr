package dawr.core.discovery

import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceKind.ANDROID_EMU
import dawr.core.DeviceKind.ANDROID_REAL
import dawr.core.DeviceState.OFFLINE
import dawr.core.DeviceState.ONLINE
import dawr.core.DeviceState.SHUTDOWN
import dawr.core.DeviceState.UNAUTHORIZED
import dawr.core.Discovery
import dawr.core.FoundDevice
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.fail

class AdbProviderTest {
    private val header = "List of devices attached\n"

    private fun properties(serial: String) = "adb -s $serial shell " + listOf(
        "ro.product.model", "ro.build.version.release", "ro.build.version.sdk", "ro.serialno",
        "ro.hardware", "ro.boot.qemu.avd_name", "ro.kernel.qemu.avd_name",
    ).joinToString("; ") { "getprop $it" }

    private fun values(model: String, release: Int, api: Int, serial: String, hardware: String = "qcom", avd: String = "", oldAvd: String = "") =
        listOf(model, release, api, serial, hardware, avd, oldAvd).joinToString("") { "$it\r\n" }

    private fun discover(vararg answers: Pair<String, String>, emulator: String? = "/sdk/emulator") =
        AdbProvider(Path("/sdk/adb"), emulator?.let(::Path), tools(*answers)).discover()

    @Test
    fun `finds phones, running emulators and stopped AVDs`() {
        val found = discover(
            "adb devices -l" to header +
                "emulator-5554          device product:sdk_gphone64_arm64 model:sdk_gphone64_arm64 device:emu64a transport_id:1\n" +
                "PHONE0001              device usb:1-1 product:o1s model:SM_G991B device:o1s transport_id:2\n\n",
            "adb -s emulator-5554 emu avd name" to "Pixel_7\r\nOK\r\n",
            properties("emulator-5554") to values("sdk_gphone64_arm64", 16, 36, "EMULATOR36X", "ranchu"),
            properties("PHONE0001") to values("SM-G991B", 14, 34, "PHONE0001"),
            "emulator -list-avds" to "INFO    | Storing crashdata in: /tmp/x\nPixel_7\nTablet-API.34\n",
        )

        assertEquals(
            Discovery(
                listOf(
                    FoundDevice("android:PHONE0001", ANDROID_REAL, "PHONE0001", "SM-G991B", "Android 14", 34, ONLINE),
                    FoundDevice("android:avd:Pixel_7", ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 16", 36, ONLINE),
                    FoundDevice("android:avd:Tablet-API.34", ANDROID_EMU, "Tablet-API.34", "Tablet-API.34", null, null, SHUTDOWN),
                ),
            ),
            found,
        )
    }

    @Test
    fun `an AVD is ready when Android has booted`() {
        var booted = ""
        val answers = mapOf(
            "adb devices -l" to { header + "emulator-5554 device transport_id:1\nemulator-5556 device transport_id:2\nemulator-5558 offline transport_id:3\n" },
            "adb -s emulator-5554 emu avd name" to { "Tablet\r\nOK\r\n" },
            "adb -s emulator-5556 emu avd name" to { "Pixel_7\r\nOK\r\n" },
            "adb -s emulator-5556 shell getprop sys.boot_completed" to { booted },
        )
        val provider = AdbProvider(Path("/sdk/adb"), Path("/sdk/emulator"), FakeTools(answers))
        val avd = Device("android:avd:Pixel_7", ANDROID_EMU, "Pixel_7", "Pixel_7", null, SHUTDOWN)

        assertFalse(provider.isReady(avd))
        booted = "1\r\n"
        assertEquals(true, provider.isReady(avd))
        assertFalse(provider.isReady(avd.copy(id = "android:avd:Other")))
    }

    @Test
    fun `tells whether a device is still at its address without asking others`() {
        val tools = tools(
            "adb -s emulator-5554 emu avd name" to "Pixel_7\r\nOK\r\n",
            properties("emulator-5554") to values("sdk_gphone64_arm64", 16, 36, "EMULATOR36X", "ranchu"),
            properties("PHONE0001") to values("SM-G991B", 14, 34, "PHONE0001"),
        )
        val provider = AdbProvider(Path("/sdk/adb"), null, tools)
        fun check(id: String, kind: DeviceKind, serial: String) = provider.isAtItsAddress(Device(id, kind, serial, "x", null, ONLINE))

        assertEquals(true, check("android:avd:Pixel_7", ANDROID_EMU, "emulator-5554"))
        assertEquals(false, check("android:avd:Tablet", ANDROID_EMU, "emulator-5554"))
        assertEquals(false, check("android:avd:Pixel_7", ANDROID_EMU, "emulator-5556"))
        assertEquals(true, check("android:PHONE0001", ANDROID_REAL, "PHONE0001"))
        assertEquals(false, check("android:PHONE0002", ANDROID_REAL, "PHONE0001"))
        assertFalse(tools.calls.any { "devices" in it })
    }

    @Test
    fun `phones that cannot be used keep their state and are not asked for details`() {
        val found = discover(
            "adb devices -l" to "* daemon not running; starting now at tcp:5037\n* daemon started successfully\n" + header +
                "PHONE0001              unauthorized usb:1-1 transport_id:1\n" +
                "PHONE0002              no permissions (user in plugdev group; are your udev rules wrong?); see [http://x] usb:1-2 transport_id:2\n" +
                "PHONE0003              offline usb:1-3 transport_id:3\n" +
                "PHONE0004              recovery usb:1-4 product:o1s model:SM_G991B device:o1s transport_id:4\n",
            "emulator -list-avds" to "",
        )

        assertEquals(
            listOf(UNAUTHORIZED to null, UNAUTHORIZED to null, OFFLINE to null, OFFLINE to "SM G991B"),
            found.devices.map { it.state to it.name },
        )
    }

    @Test
    fun `one phone on USB and Wi-Fi is one device, by its hardware serial`() {
        val wifi = "adb-PHONE0001-aBcDeF (2)._adb-tls-connect._tcp"
        val found = discover(
            "adb devices -l" to header +
                "$wifi device product:o1s model:SM_G991B device:o1s transport_id:1\n" +
                "10.0.0.5:5555          device product:p model:P device:p transport_id:3\n" +
                "PHONE0001              device usb:1-1 product:o1s model:SM_G991B device:o1s transport_id:2\n",
            properties(wifi) to values("SM-G991B", 14, 34, "PHONE0001"),
            properties("PHONE0001") to values("SM-G991B", 14, 34, "PHONE0001"),
            properties("10.0.0.5:5555") to values("P", 15, 35, "PHONE0002"),
            "emulator -list-avds" to "",
        )

        assertEquals(
            setOf("android:PHONE0001" to "PHONE0001", "android:PHONE0002" to "10.0.0.5:5555"),
            found.devices.map { it.id to it.nativeId }.toSet(),
        )
    }

    @Test
    fun `a working Wi-Fi connection wins over an unauthorized cable`() {
        val found = discover(
            "adb devices -l" to header + "PHONE0001 unauthorized usb:1-1 transport_id:2\n10.0.0.5:5555 device model:P transport_id:3\n",
            properties("10.0.0.5:5555") to values("P", 15, 35, "PHONE0001"),
            "emulator -list-avds" to "",
        )

        assertEquals(listOf("10.0.0.5:5555" to ONLINE), found.devices.map { it.nativeId to it.state })
    }

    @Test
    fun `a Wi-Fi phone is left out until its serial is readable, with a warning only when it is online`() {
        val offline = discover("adb devices -l" to header + "10.0.0.5:5555 offline transport_id:3\n", "emulator -list-avds" to "")
        val online = discover("adb devices -l" to header + "10.0.0.5:5555 device transport_id:3\n", "emulator -list-avds" to "")

        assertEquals(Discovery(emptyList()), offline)
        assertEquals(Discovery(emptyList(), listOf("cannot identify the phone at 10.0.0.5:5555"), setOf("10.0.0.5:5555")), online)
    }

    @Test
    fun `an emulator without a readable name hides no other device and no AVD is called stopped`() {
        val found = discover(
            "adb devices -l" to header + "emulator-5554 offline transport_id:1\nPHONE0001 device usb:1-1 model:P transport_id:2\n",
            properties("PHONE0001") to values("P", 14, 34, "PHONE0001"),
            "emulator -list-avds" to "Pixel_7\n",
        )

        assertEquals(listOf("android:PHONE0001"), found.devices.map { it.id })
        assertEquals(listOf("cannot read the AVD name of emulator-5554"), found.warnings)
        assertEquals(setOf("emulator-5554"), found.unanswered)
    }

    @Test
    fun `an online phone whose details fail is left out with a warning`() {
        val found = discover("adb devices -l" to header + "PHONE0001 device usb:1-1 model:SM_G991B transport_id:2\n", "emulator -list-avds" to "Pixel_7\n")

        val stopped = FoundDevice("android:avd:Pixel_7", ANDROID_EMU, "Pixel_7", "Pixel_7", null, null, SHUTDOWN)
        assertEquals(Discovery(listOf(stopped), listOf("cannot identify the phone at PHONE0001"), setOf("PHONE0001")), found)
    }

    @Test
    fun `a phone whose cable serial differs from its hardware serial is still one device`() {
        val found = discover(
            "adb devices -l" to header + "CABLE1 device usb:1-1 model:P transport_id:1\nadb-PHONE0001-abc._adb._tcp device model:P transport_id:2\n",
            properties("CABLE1") to values("P", 14, 34, "PHONE0001"),
            properties("adb-PHONE0001-abc._adb._tcp") to values("P", 14, 34, "PHONE0001"),
            "emulator -list-avds" to "",
        )

        assertEquals(listOf("android:PHONE0001" to "CABLE1"), found.devices.map { it.id to it.nativeId })
    }

    @Test
    fun `an online phone that does not tell its hardware serial is left out, on a cable too`() {
        val found = discover(
            "adb devices -l" to header + "CABLE1 device usb:1-1 transport_id:1\n10.0.0.5:5555 device transport_id:2\n",
            properties("CABLE1") to values("P", 14, 34, ""),
            properties("10.0.0.5:5555") to values("P", 14, 34, "unknown"),
            "emulator -list-avds" to "",
        )

        val warnings = listOf("cannot identify the phone at CABLE1", "cannot identify the phone at 10.0.0.5:5555")
        assertEquals(Discovery(emptyList(), warnings, setOf("CABLE1", "10.0.0.5:5555")), found)
    }

    @Test
    fun `an emulator that is also connected by address is one device`() {
        val found = discover(
            "adb devices -l" to header + "127.0.0.1:5555 device model:sdk transport_id:1\nemulator-5554 device model:sdk transport_id:2\n",
            "adb -s emulator-5554 emu avd name" to "Pixel_7\nOK\n",
            properties("emulator-5554") to values("sdk", 16, 36, "EMULATOR36X", "ranchu", "Pixel_7"),
            properties("127.0.0.1:5555") to values("sdk", 16, 36, "EMULATOR36X", "ranchu", "Pixel_7"),
            "emulator -list-avds" to "Pixel_7\n",
        )

        assertEquals(listOf(FoundDevice("android:avd:Pixel_7", ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 16", 36, ONLINE)), found.devices)
    }

    @Test
    fun `an emulator connected only by address goes by its AVD, on old system images too`() {
        val found = discover(
            "adb devices -l" to header + "127.0.0.1:5555 device model:sdk transport_id:1\n127.0.0.1:5557 device model:sdk transport_id:2\n",
            properties("127.0.0.1:5555") to values("sdk", 16, 36, "EMULATOR36X", "ranchu", "Pixel_7"),
            properties("127.0.0.1:5557") to values("sdk", 9, 28, "EMULATOR28X", "ranchu", "", "Old_AVD"),
            "emulator -list-avds" to "Pixel_7\nOld_AVD\n",
        )

        assertEquals(
            listOf(Triple("android:avd:Pixel_7", "127.0.0.1:5555", ONLINE), Triple("android:avd:Old_AVD", "127.0.0.1:5557", ONLINE)),
            found.devices.map { Triple(it.id, it.nativeId, it.state) },
        )
    }

    @Test
    fun `an emulator by address without a name is never listed as a phone`() {
        val found = discover(
            "adb devices -l" to header + "127.0.0.1:5555 device model:sdk transport_id:1\n",
            properties("127.0.0.1:5555") to values("sdk", 16, 36, "EMULATOR36X", "ranchu"),
            "emulator -list-avds" to "Pixel_7\n",
        )

        assertEquals(Discovery(emptyList(), listOf("cannot read the AVD name of 127.0.0.1:5555"), setOf("127.0.0.1:5555")), found)
    }

    @Test
    fun `two running copies of one AVD are one device, the online one with the lowest port`() {
        fun nativeId(first: String, second: String, third: String): List<String> = discover(
            "adb devices -l" to header + "emulator-5558 $third\nemulator-5556 $second\nemulator-5554 $first\n",
            *listOf("emulator-5554", "emulator-5556", "emulator-5558").flatMap {
                listOf("adb -s $it emu avd name" to "Pixel_7\nOK\n", properties(it) to values("sdk", 16, 36, "EMULATOR36X", "ranchu", "Pixel_7"))
            }.toTypedArray(),
            "emulator -list-avds" to "Pixel_7\n",
        ).devices.map { it.nativeId }

        assertEquals(listOf("emulator-5554"), nativeId("device", "device", "device"))
        assertEquals(listOf("emulator-5556"), nativeId("offline", "device", "device"))
    }

    @Test
    fun `a failing AVD list is a warning and phones still show`() {
        val found = discover("adb devices -l" to header + "PHONE0001 offline transport_id:2\n")

        assertEquals(1, found.devices.size)
        assertEquals(listOf("cannot list AVDs: unexpected command: emulator -list-avds"), found.warnings)
    }

    @Test
    fun `a missing emulator tool is not a warning`() {
        assertEquals(Discovery(emptyList()), discover("adb devices -l" to header, emulator = null))
    }

    @Test
    fun `a failing adb fails the source, and no adb means no source`() {
        assertFailsWith<ToolFailedException> { discover() }
        assertFalse(AdbProvider(null, Path("/sdk/emulator"), tools()).isAvailable())
    }

    @Test
    fun `two phones with the same hardware serial are both left out`() {
        val found = discover(
            "adb devices -l" to header + "CABLE1 device usb:1-1 transport_id:1\nCABLE2 device usb:1-2 transport_id:2\nPHONE0002 device usb:1-3 transport_id:3\n",
            properties("CABLE1") to values("P", 14, 34, "0123456789ABCDEF"),
            properties("CABLE2") to values("P", 14, 34, "0123456789ABCDEF"),
            properties("PHONE0002") to values("Q", 14, 34, "PHONE0002"),
            "emulator -list-avds" to "",
        )

        assertEquals(listOf("android:PHONE0002"), found.devices.map { it.id })
        assertEquals(listOf("CABLE1 and CABLE2 report the same serial 0123456789ABCDEF"), found.warnings)
        assertEquals(setOf("CABLE1", "CABLE2"), found.unanswered)
    }

    @Test
    fun `an offline local address may be an AVD, so none is called stopped, but an offline Wi-Fi phone may not`() {
        fun avds(address: String) = discover("adb devices -l" to header + "$address offline transport_id:1\n", "emulator -list-avds" to "Pixel_7\n")

        listOf("127.0.0.1:5555", "localhost:5555", "[::1]:5555").forEach { assertEquals(Discovery(emptyList()), avds(it)) }
        listOf("10.0.0.5:5555", "adb-PHONE0001-abc._adb._tcp", "adb-PHONE0001-abc._adb-tls-connect._tcp").forEach {
            assertEquals(listOf("android:avd:Pixel_7" to SHUTDOWN), avds(it).devices.map { device -> device.id to device.state })
        }
    }

    @Test
    fun `an online device that does not report its hardware is never taken for a phone`() {
        val found = discover(
            "adb devices -l" to header + "127.0.0.1:5555 device transport_id:1\nemulator-5554 device transport_id:2\nPHONE0001 device usb:1-1 transport_id:3\n",
            "adb -s emulator-5554 emu avd name" to "Pixel_7\nOK\n",
            properties("emulator-5554") to values("sdk", 16, 36, "EMULATOR36X", "ranchu", "Pixel_7"),
            properties("127.0.0.1:5555") to values("sdk", 16, 36, "EMULATOR36X", hardware = ""),
            properties("PHONE0001") to values("P", 14, 34, "PHONE0001", hardware = ""),
            "emulator -list-avds" to "",
        )

        assertEquals(listOf("android:avd:Pixel_7"), found.devices.map { it.id })
        assertEquals(setOf("127.0.0.1:5555", "PHONE0001"), found.unanswered)
        assertEquals(listOf("cannot identify the phone at PHONE0001", "cannot identify the phone at 127.0.0.1:5555"), found.warnings.sortedDescending())
    }

    /** Answers only after as many devices as [devices] were asked, so asking one after the other fails the test. */
    private fun together(devices: Int, vararg answers: Pair<String, String>): Map<String, () -> String> {
        val asked = CountDownLatch(devices)
        return answers.associate { (call, text) ->
            call to {
                asked.countDown()
                if (asked.await(5, TimeUnit.SECONDS)) text else fail("asked one after the other")
            }
        }
    }

    @Test
    fun `all devices are asked at once, and the result keeps its order`() {
        val serials = (1..12).map { "PHONE%04d".format(it) }
        val list = "adb devices -l" to { header + serials.joinToString("") { "$it device usb:1-1 transport_id:1\n" } }
        // The last three do not say what they are.
        val answers = together(serials.size, *serials.map { properties(it) to values("P", 14, 34, it, hardware = if (it > "PHONE0009") "" else "qcom") }.toTypedArray())

        val found = AdbProvider(Path("/sdk/adb"), null, FakeTools(answers + list)).discover()

        assertEquals(serials.take(9).map { "android:$it" }, found.devices.map { it.id })
        assertEquals(serials.drop(9).map { "cannot identify the phone at $it" }, found.warnings)
        assertEquals(serials.drop(9).toSet(), found.unanswered)
    }

    @Test
    fun `the emulator that boots is looked for among all of them at once`() {
        val list = "adb devices -l" to { header + "emulator-5554 device transport_id:1\nemulator-5556 device transport_id:2\n" }
        val names = together(2, "adb -s emulator-5554 emu avd name" to "Other\nOK\n", "adb -s emulator-5556 emu avd name" to "Pixel_7\nOK\n")
        val booted = "adb -s emulator-5556 shell getprop sys.boot_completed" to { "1\n" }
        val avd = Device("android:avd:Pixel_7", ANDROID_EMU, "Pixel_7", "Pixel_7", null, SHUTDOWN)

        assertEquals(true, AdbProvider(Path("/sdk/adb"), null, FakeTools(names + list + booted)).isReady(avd))
    }

    private val phone = Device("android:PHONE0001", ANDROID_REAL, "PHONE0001", "SM-G991B", "Android 14", ONLINE)
    private val look = "adb -s PHONE0001 shell echo $$; ps -A -o PID,PPID,USER,ETIME,NAME; dumpsys activity processes | grep -A 20 'Instrumentation #'; true"

    private fun processes(vararg lines: String) = "700\n  PID  PPID USER             ELAPSED NAME\n" + lines.joinToString("") { "$it\r\n" }

    private fun test(app: String, vararg pids: Int) = "    Instrumentation #0: ActiveInstrumentation{9e410e2 {$app.test/t.Run} 1 procs}\n" +
        "      mClass=ComponentInfo{$app.test/t.Run} mFinished=false\n      mRunningProcesses:\n" +
        pids.withIndex().joinToString("") { (index, pid) -> "        #$index: ProcessRecord{ebebf6c $pid:$app/u0a216}\n" } +
        "      mTargetProcesses=[$app]\n      mTargetInfo=ApplicationInfo{792f730 $app}\n"

    /** Clears after a command that started 100 seconds ago. Returns what was ended, and the command that did it. */
    private fun clear(running: String): Pair<List<String>, String?> {
        val tools = FakeTools(
            mapOf(properties("PHONE0001") to { values("SM-G991B", 14, 34, "PHONE0001") }, look to { running }) +
                listOf("kill -9 610 611; true", "am force-stop app.one; true", "kill -9 610; am force-stop app.one; true").associate { "adb -s PHONE0001 shell $it" to { "" } },
        )
        val ended = AdbProvider(Path("/sdk/adb"), null, tools).clear(phone, Instant.now().minusSeconds(100))
        return ended to tools.calls.last().takeIf { it != look }?.removePrefix("adb -s PHONE0001 shell ")
    }

    @Test
    fun `what the shell started after the command ends, and nothing else`() {
        val running = processes(
            "  500     1 shell        17:34:22 adbd",
            "  520     1 u0_a163         00:05 com.example.app",
            "  530   300 shell           00:05 com.android.shell",
            "  540   500 shell           00:07 abb",
            "  600   500 shell      1-00:00:20 app_process",
            "  601   500 shell           02:10 sh",
            "  610   500 shell           01:35 app_process",
            "  611   610 shell           00:04 com.android.commands.monkey",
            "  700   500 shell           00:00 sh",
            "  701   700 shell           00:00 ps",
        )

        assertEquals(listOf("app_process", "com.android.commands.monkey") to "kill -9 610 611; true", clear(running))
    }

    @Test
    fun `an age can be a second too high`() {
        val running = processes("  602   500 shell           01:42 sleep", "  610   500 shell           01:41 app_process", "  611   500 shell           01:40 sh")

        assertEquals(listOf("app_process", "sh") to "kill -9 610 611; true", clear(running))
    }

    @Test
    fun `a test goes on without its shell, so its app is stopped`() {
        val started = arrayOf("  800   300 u0_a216         00:30 app.one", "  801   300 u0_a216         00:29 app.one:remote")

        assertEquals(listOf("app.one") to "am force-stop app.one; true", clear(processes(*started) + test("app.one", 800, 801)))
        assertEquals(
            listOf("app_process", "app.one") to "kill -9 610; am force-stop app.one; true",
            clear(processes("  610   500 shell           00:31 app_process", *started) + test("app.one", 800, 801)),
        )
    }

    @Test
    fun `a test from before the command goes on, and an idle device is left alone`() {
        val older = processes("  800   300 u0_a216         09:30 app.one") + test("app.one", 800)

        assertEquals(emptyList<String>() to null, clear(older))
        assertEquals(emptyList<String>() to null, clear(processes()))
    }

    @Test
    fun `a device that does not say what runs is not taken for a clean one`() {
        val refused = assertFailsWith<ToolFailedException> { clear("700\nps: unknown option\n") }
        assertEquals("it does not list its processes", refused.message)

        val gone = AdbProvider(Path("/sdk/adb"), null, tools())
        assertEquals("it does not answer", assertFailsWith<ToolFailedException> { gone.clear(phone, Instant.now()) }.message)
    }
}
